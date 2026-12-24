package app.codexphonelite;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Local transcript. Codex independently persists the model conversation in its private registry. */
final class ChatHistory {
    record Entry(String id, String kind, String text, String status) {}
    record Session(String id, String title, long updatedAt) {}
    enum StepState { PENDING, NOT_APPLIED, OBSERVED, UNVERIFIED }
    record PhoneStep(String tool, String app, StepState state) {}
    record PhoneTask(String prompt, String target, String lastAction, String lastApp, PhoneStep step, boolean currentPage, boolean autonomous) {
        PhoneTask(String prompt, String target, String lastAction, String lastApp, PhoneStep step, boolean currentPage) {
            this(prompt, target, lastAction, lastApp, step, currentPage, false);
        }
        PhoneTask(String prompt, String target, String lastAction, String lastApp, PhoneStep step) {
            this(prompt, target, lastAction, lastApp, step, false);
        }
        PhoneTask(String prompt, String target, String lastAction, String lastApp) {
            this(prompt, target, lastAction, lastApp, null);
        }
        PhoneTask(String prompt, String target, String lastAction) { this(prompt, target, lastAction, null, null); }
    }

    private static final int MAX_ENTRIES = 240;
    private static final int MAX_TEXT = 64_000;
    private static final int MAX_CHARS = 350_000;
    private static final String LEGACY = "legacy";
    private static ChatHistory instance;
    private final Context context;
    private final SharedPreferences preferences;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final LinkedHashMap<String, Entry> entries = new LinkedHashMap<>();
    private final LinkedHashMap<String, Session> sessions = new LinkedHashMap<>();
    private final Runnable savePending = this::save;
    private String owner;
    private String sessionId;
    private String thread;
    private String model = "";
    private String selectedModel = "";
    private boolean phoneMode;
    private boolean autonomous;
    private String targetApp;
    private PhoneTask phoneTask;
    private int characters;
    private long revision;
    private boolean dirty;

    static ChatHistory get(Context context) {
        if (instance == null) instance = new ChatHistory(context.getApplicationContext());
        return instance;
    }

    private ChatHistory(Context context) {
        this.context = context;
        preferences = context.getSharedPreferences("conversations", Context.MODE_PRIVATE);
        load(preferences.getString("active", null));
        finishTools("已中断");
    }

    static String accountKey(String email) {
        if (email == null || email.isBlank()) return null;
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(email.strip().toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8));
            StringBuilder key = new StringBuilder(64);
            for (byte value : digest) {
                key.append(Character.forDigit((value & 255) >>> 4, 16));
                key.append(Character.forDigit(value & 15, 16));
            }
            return key.toString();
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    String owner() { return owner; }
    String sessionId() { return sessionId; }
    String thread() { return thread; }
    String model() { return model; }
    String selectedModel() { return selectedModel; }
    boolean phoneMode() { return phoneMode; }
    boolean autonomous() { return autonomous; }
    String targetApp() { return autonomous ? null : targetApp; }
    PhoneTask phoneTask() { return phoneTask; }
    String sessionTitle() { return sessionId == null ? "会话" : sessions.get(sessionId).title; }
    List<Session> sessions() {
        return sessions.values().stream().sorted(Comparator.comparingLong(Session::updatedAt).reversed())
                .collect(java.util.stream.Collectors.toList());
    }
    long revision() { return revision; }
    List<Entry> entries() { return List.copyOf(entries.values()); }

    void activate(String key) {
        if (java.util.Objects.equals(owner, key)) return;
        save();
        load(key);
        preferences.edit().putString("active", owner).apply();
        finishTools("已中断");
    }

    private void load(String key) {
        owner = key != null && key.matches("[a-f0-9]{64}") ? key : null;
        sessions.clear();
        if (owner == null) { loadSession(null); return; }
        try {
            JSONArray catalog = new JSONArray(preferences.getString("sessions_" + owner, "[]"));
            for (int i = 0; i < catalog.length(); i++) {
                JSONObject row = catalog.optJSONObject(i);
                if (row == null) continue;
                String id = row.optString("id");
                if (id.equals(LEGACY) || id.matches("[a-f0-9-]{36}"))
                    sessions.put(id, new Session(id, row.optString("title", "新会话"), row.optLong("updatedAt")));
            }
        } catch (JSONException ignored) { }
        if (sessions.isEmpty()) {
            if (preferences.contains("chat_" + owner)) {
                sessions.put(LEGACY, new Session(LEGACY, "之前的会话", System.currentTimeMillis()));
                loadSession(LEGACY);
                entries.values().stream().filter(entry -> entry.kind.equals("user")).findFirst().ifPresent(entry ->
                        sessions.put(LEGACY, new Session(LEGACY, title(entry.text), System.currentTimeMillis())));
                saveCatalog();
                return;
            }
            loadSession(null);
            createSession();
            return;
        }
        String active = preferences.getString("selected_" + owner, "");
        loadSession(sessions.containsKey(active) ? active : sessions().get(0).id);
    }

    boolean createSession() {
        if (owner == null) return false;
        save();
        String id = UUID.randomUUID().toString();
        sessions.put(id, new Session(id, "新会话", System.currentTimeMillis()));
        loadSession(id);
        saveCatalog();
        return true;
    }

    boolean selectSession(String id) {
        if (!sessions.containsKey(id) || id.equals(sessionId)) return false;
        save();
        loadSession(id);
        finishTools("已中断");
        saveCatalog();
        return true;
    }

    private void saveCatalog() {
        JSONArray rows = new JSONArray();
        for (Session entry : sessions.values()) rows.put(J.obj("id", entry.id, "title", entry.title, "updatedAt", entry.updatedAt));
        preferences.edit().putString("sessions_" + owner, rows.toString()).putString("selected_" + owner, sessionId).apply();
    }

    private SharedPreferences transcript() {
        return LEGACY.equals(sessionId) ? preferences
                : context.getSharedPreferences("conversation_" + owner + "_" + sessionId, Context.MODE_PRIVATE);
    }

    private String transcriptKey() { return LEGACY.equals(sessionId) ? "chat_" + owner : "payload"; }

    private void loadSession(String id) {
        sessionId = id;
        entries.clear();
        characters = 0;
        model = "";
        selectedModel = "";
        phoneMode = LEGACY.equals(id);
        autonomous = false;
        targetApp = null;
        phoneTask = null;
        thread = null;
        revision++;
        if (id == null) return;
        try {
            JSONObject stored = new JSONObject(transcript().getString(transcriptKey(), "{}"));
            thread = stored.optString("thread", null);
            model = stored.optString("model");
            String chosen = stored.optString("selectedModel");
            selectedModel = validModel(chosen) ? chosen : "";
            phoneMode = stored.optBoolean("phoneMode", phoneMode);
            autonomous = phoneMode && stored.optBoolean("autonomous");
            targetApp = stored.optString("targetApp", null);
            String checkpoint = checkpointStore().getString(checkpointKey(), null);
            JSONObject task = checkpoint == null ? stored.optJSONObject("phoneTask")
                    : checkpoint.isEmpty() ? null : new JSONObject(checkpoint);
            if (task != null && !task.optString("prompt").isBlank()) {
                // The target is omitted for tasks using the user's all-app permission.
                String target = task.isNull("target") ? null : task.optString("target");
                if (target == null || !target.isBlank()) {
                    PhoneStep step = null;
                    var progress = task.optJSONObject("step");
                    if (progress != null) {
                        try {
                            step = new PhoneStep(progress.getString("tool"), progress.getString("app"),
                                    StepState.valueOf(progress.getString("state")));
                        } catch (IllegalArgumentException | JSONException ignored) { }
                    }
                    phoneTask = new PhoneTask(task.optString("prompt"), target,
                            task.optString("lastAction"), task.optString("lastApp", null), step, task.optBoolean("currentPage"), task.optBoolean("autonomous"));
                }
            }
            JSONArray list = stored.optJSONArray("entries");
            if (list == null) return;
            for (int i = 0; i < list.length(); i++) {
                JSONObject row = list.optJSONObject(i);
                if (row == null || row.optString("id").isEmpty()) continue;
                Entry entry = new Entry(row.optString("id"), row.optString("kind"), row.optString("text"), row.optString("status"));
                entries.put(entry.id, entry);
                characters += entry.text.length();
            }
        } catch (JSONException ignored) {
            // An unreadable local transcript is isolated from the runtime and account credentials.
        }
    }

    void chooseModel(String value) {
        if (value == null || (!value.isEmpty() && !validModel(value)) || selectedModel.equals(value)) return;
        selectedModel = value;
        changed();
        save();
    }

    void setPhoneMode(boolean enabled) {
        setMode(enabled, false);
    }

    void setMode(boolean enabled, boolean automatic) {
        if (phoneMode == enabled && autonomous == automatic) return;
        autonomous = enabled && automatic;
        phoneMode = enabled;
        changed();
        save();
    }

    void chooseTarget(String pkg) {
        if (java.util.Objects.equals(targetApp, pkg)) return;
        targetApp = pkg;
        changed();
        save();
    }

    private SharedPreferences checkpointStore() {
        return context.getSharedPreferences("phone_checkpoint_" + owner, Context.MODE_PRIVATE);
    }

    private String checkpointKey() { return "session_" + sessionId; }

    boolean setPhoneTask(PhoneTask task) {
        if (java.util.Objects.equals(phoneTask, task)) return true;
        if (sessionId == null) return false;
        PhoneStep step = task == null ? null : task.step;
        JSONObject value = task == null ? null : J.obj("prompt", task.prompt, "target", task.target,
                "lastAction", task.lastAction, "lastApp", task.lastApp, "currentPage", task.currentPage, "autonomous", task.autonomous, "step", step == null ? null
                        : J.obj("tool", step.tool, "app", step.app, "state", step.state.name()));
        // Commit this small record separately so a process death cannot lose a dispatched action.
        if (!checkpointStore().edit().putString(checkpointKey(), value == null ? "" : value.toString()).commit())
            return false;
        phoneTask = task;
        revision++;
        return true;
    }

    void bindThread(String id, String reportedModel) {
        thread = id;
        model = validModel(reportedModel) ? reportedModel : "";
        changed();
        save();
    }

    void updateModel(String value) {
        if (!validModel(value) || model.equals(value)) return;
        model = value;
        changed();
    }

    static boolean validModel(String value) {
        return value != null && value.matches("[A-Za-z0-9][A-Za-z0-9_./:-]{0,99}");
    }

    void user(String text) {
        Session active = sessions.get(sessionId);
        if (active == null) return;
        boolean first = entries.values().stream().noneMatch(entry -> entry.kind.equals("user"));
        sessions.put(active.id, new Session(active.id, first ? title(text) : active.title, System.currentTimeMillis()));
        saveCatalog();
        put(new Entry("local-" + UUID.randomUUID(), "user", text, ""));
        save();
    }

    private static String title(String text) {
        String clean = text.replaceAll("[\\p{Cf}\\p{Cc}]", " ").strip();
        int count = clean.codePointCount(0, clean.length());
        if (count <= 36) return clean.isEmpty() ? "新会话" : clean;
        return clean.substring(0, clean.offsetByCodePoints(0, 36)) + "…";
    }

    void agent(String id, String text, boolean delta) {
        Entry old = entries.get(id);
        String previous = delta && old != null ? old.text : "";
        if (text.isEmpty() && old != null) return;
        int count = Math.min(text.length(), Math.max(0, MAX_TEXT - previous.length()));
        put(new Entry(id, "assistant", previous + text.substring(0, count), ""));
    }

    void tool(String id, String name, String status) { put(new Entry(id, "tool", name, status)); }

    void finishTools(String status) {
        boolean updated = false;
        for (var row : entries.entrySet()) {
            Entry entry = row.getValue();
            if (entry.kind.equals("tool") && entry.status.equals("执行中")) {
                row.setValue(new Entry(entry.id, entry.kind, entry.text, status));
                updated = true;
            }
        }
        if (updated) changed();
    }

    void notice(String text) {
        if (owner != null) put(new Entry("local-" + UUID.randomUUID(), "notice", text, ""));
    }

    private void put(Entry entry) {
        Entry previous = entries.get(entry.id);
        if (entry.equals(previous)) return;
        if (previous != null) characters -= previous.text.length();
        entries.put(entry.id, entry);
        characters += entry.text.length();
        while (entries.size() > MAX_ENTRIES || characters > MAX_CHARS) {
            var iterator = entries.values().iterator();
            characters -= iterator.next().text.length();
            iterator.remove();
        }
        changed();
    }

    private void changed() {
        revision++;
        if (!dirty) main.postDelayed(savePending, 600);
        dirty = true;
    }

    void save() {
        main.removeCallbacks(savePending);
        if (!dirty) return;
        dirty = false;
        if (sessionId == null) return;
        JSONArray rows = new JSONArray();
        for (Entry entry : entries.values()) {
            rows.put(J.obj("id", entry.id, "kind", entry.kind, "text", entry.text, "status", entry.status));
        }
        var value = J.obj("thread", thread, "model", model, "selectedModel", selectedModel,
                "phoneMode", phoneMode, "autonomous", autonomous, "targetApp", targetApp, "entries", rows);
        // Keep old checkpoints until this chat writes its first separate checkpoint.
        if (phoneTask != null && !checkpointStore().contains(checkpointKey()))
            J.put(value, "phoneTask", J.obj("prompt", phoneTask.prompt, "target", phoneTask.target,
                    "lastAction", phoneTask.lastAction, "lastApp", phoneTask.lastApp, "currentPage", phoneTask.currentPage, "autonomous", phoneTask.autonomous));
        transcript().edit().putString(transcriptKey(), value.toString()).apply();
    }
}
