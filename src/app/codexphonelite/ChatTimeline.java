package app.codexphonelite;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.ListView;
import android.widget.TextView;
import java.util.List;

final class ChatTimeline extends ListView {
    private final Rows rows = new Rows();
    private final WorkTheme theme;
    private long revision = -1;

    ChatTimeline(Context context, WorkTheme theme) {
        super(context);
        this.theme = theme;
        setDivider(null);
        setDividerHeight(0);
        setPadding(0, WorkTheme.dp(context, 12), 0, WorkTheme.dp(context, 6));
        setTranscriptMode(TRANSCRIPT_MODE_NORMAL);
        setAdapter(rows);
        setContentDescription("对话记录");
    }

    void update(ChatHistory history) {
        if (revision == history.revision()) return;
        boolean firstDisplay = rows.entries.isEmpty();
        revision = history.revision();
        rows.entries = history.entries();
        rows.notifyDataSetChanged();
        if (firstDisplay && !rows.entries.isEmpty()) post(() -> {
            int last = rows.entries.size() - 1;
            if (getLastVisiblePosition() < last) setSelection(last);
        });
    }

    private int dp(int value) { return WorkTheme.dp(getContext(), value); }

    private final class Rows extends BaseAdapter {
        List<ChatHistory.Entry> entries = List.of();

        @Override public int getCount() { return entries.size(); }
        @Override public ChatHistory.Entry getItem(int index) { return entries.get(index); }
        @Override public long getItemId(int index) { return getItem(index).id().hashCode(); }
        @Override public boolean hasStableIds() { return true; }
        @Override public boolean isEnabled(int index) { return false; }
        @Override public int getViewTypeCount() { return 3; }

        @Override public int getItemViewType(int index) {
            return switch (getItem(index).kind()) {
                case "user" -> 0;
                case "assistant" -> 1;
                default -> 2;
            };
        }

        @Override public View getView(int index, View recycled, ViewGroup parent) {
            int type = getItemViewType(index);
            FrameLayout row = (FrameLayout) recycled;
            if (row == null) {
                row = new FrameLayout(getContext());
                row.setPadding(dp(4), dp(3), dp(4), dp(type == 2 ? 8 : 16));
                TextView text = new TextView(getContext());
                text.setTextSize(type == 2 ? 14 : 16);
                text.setTextIsSelectable(type != 2);
                text.setLineHeight((int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP,
                        type == 2 ? 20 : 26, getResources().getDisplayMetrics()));
                int width = type == 0 ? -2 : -1;
                int gravity = type == 0 ? Gravity.END : Gravity.START;
                if (type == 0) {
                    text.setBackground(WorkTheme.shape(getContext(), theme.chatSurface(), 18, 0));
                    text.setTextColor(theme.dark() ? 0xffffffff : theme.text());
                    text.setPadding(dp(16), dp(8), dp(16), dp(8));
                } else {
                    text.setTextColor(type == 2 ? theme.secondary() : theme.text());
                }
                row.addView(text, new FrameLayout.LayoutParams(width, -2, gravity));
            }
            var entry = getItem(index);
            TextView text = (TextView) row.getChildAt(0);
            if (type == 0) text.setMaxWidth(Math.max(dp(140), Math.round(getWidth() * 0.88f)));
            if (type == 2) {
                if (entry.kind().equals("tool")) {
                    GradientDrawable marker = new GradientDrawable();
                    marker.setShape(GradientDrawable.OVAL);
                    marker.setSize(dp(6), dp(6));
                    marker.setColor(switch (entry.status()) {
                        case "完成", "自动完成" -> theme.chatAccent();
                        case "执行中" -> theme.secondary();
                        default -> theme.danger();
                    });
                    text.setCompoundDrawablePadding(dp(9));
                    text.setCompoundDrawablesRelativeWithIntrinsicBounds(marker, null, null, null);
                } else text.setCompoundDrawablesRelativeWithIntrinsicBounds(null, null, null, null);
            }
            String value = entry.status().isEmpty() ? entry.text() : entry.text() + " · " + entry.status();
            if (!value.contentEquals(text.getText())) text.setText(value);
            return row;
        }
    }
}
