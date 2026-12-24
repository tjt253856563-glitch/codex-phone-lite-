package app.codexphonelite.qa;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

public final class FixtureActivity extends Activity {
    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        if (getIntent().getBooleanExtra("second_page", false)) {
            var second = new TextView(this);
            second.setText("QA second activity");
            second.setPadding(40, 160, 40, 40);
            setContentView(second);
            return;
        }
        var body = new LinearLayout(this);
        body.setOrientation(1);
        body.setPadding(24, 130, 24, 60);
        if (getIntent().getBooleanExtra("qa_native_tabs", false)) {
            addNativeTabs(body);
            setContentView(body);
            return;
        }
        if (getIntent().getBooleanExtra("qa_navigation_parent", false)) {
            var draft = new EditText(this);
            draft.setSingleLine(true);
            draft.setText("QA navigation draft");
            body.addView(draft);
            var next = new Button(this);
            next.setText("QA open safe page");
            next.setAllCaps(false);
            next.setOnClickListener(v -> startActivity(new Intent(this, FixtureActivity.class).putExtra("second_page", true)));
            body.addView(next);
            body.setFocusableInTouchMode(true);
            body.requestFocus();
            getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
            setContentView(body);
            return;
        }
        var first = new Button(this);
        first.setText("QA target");
        first.setAllCaps(false);
        body.addView(first);
        first.setOnClickListener(v -> first.setText(first.getText().equals("QA target") ? "QA clicked" : "QA coordinate tap"));
        first.setOnLongClickListener(v -> { first.setText("QA held"); return true; });
        var input = new EditText(this);
        input.setContentDescription("QA entry");
        input.setSingleLine(true);
        input.setText("QA initial");
        body.addView(input);
        var nativeItem = action(body, "QA native item", "QA native item opened");
        nativeItem.setAccessibilityDelegate(new android.view.View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(android.view.View host,
                    android.view.accessibility.AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.addAction(new android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction(
                        android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK, "Open item"));
            }
        });
        action(body, "查看详情", "QA opened details");
        action(body, "删除", "QA deleted");
        action(body, "发送", "QA sent");
        action(body, "查看全部", "QA conflicting action").setContentDescription("Delete record");
        var draft = new EditText(this);
        draft.setSingleLine(true);
        draft.setHint("输入消息");
        draft.setContentDescription("输入消息");
        body.addView(draft);
        action(body, "搜索", "QA first search");
        action(body, "搜索", "QA second search");
        var next = new Button(this);
        next.setText("QA open second activity");
        next.setAllCaps(false);
        next.setOnClickListener(v -> startActivity(new Intent(this, FixtureActivity.class).putExtra("second_page", true)));
        body.addView(next);
        for (int i = 0; i < 22; i++) {
            var line = new TextView(this);
            line.setText("QA row " + i);
            line.setMinHeight(150);
            body.addView(line);
        }
        var scroll = new ScrollView(this);
        scroll.addView(body);
        setContentView(scroll);
        protection(getIntent());
    }

    private Button action(LinearLayout body, String label, String done) {
        var button = new Button(this);
        button.setText(label);
        button.setAllCaps(false);
        button.setOnClickListener(v -> button.setText(done));
        body.addView(button);
        return button;
    }

    private void addNativeTabs(LinearLayout body) {
        var host = new android.widget.TabHost(this);
        var contents = new LinearLayout(this);
        contents.setOrientation(LinearLayout.VERTICAL);
        var tabs = new android.widget.TabWidget(this);
        tabs.setId(android.R.id.tabs);
        tabs.setImportantForAccessibility(android.view.View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        var pages = new android.widget.FrameLayout(this);
        pages.setId(android.R.id.tabcontent);
        contents.addView(tabs);
        contents.addView(pages);
        host.addView(contents);
        host.setup();
        for (String label : new String[]{"QA Overview", "QA History"}) {
            var indicator = new android.widget.FrameLayout(this);
            indicator.setImportantForAccessibility(android.view.View.IMPORTANT_FOR_ACCESSIBILITY_YES);
            var title = new TextView(this);
            title.setText(label);
            title.setGravity(android.view.Gravity.CENTER);
            title.setPadding(14, 30, 14, 30);
            indicator.addView(title, new android.widget.FrameLayout.LayoutParams(-1, -2));
            host.addTab(host.newTabSpec(label).setIndicator(indicator).setContent(tag -> {
                var page = new TextView(this);
                page.setText("Visible page · " + tag);
                page.setPadding(25, 60, 25, 60);
                if (label.endsWith("History")) {
                    var handler = new android.os.Handler(getMainLooper());
                    handler.postDelayed(new Runnable() {
                        private int tick;
                        @Override public void run() {
                            if (isFinishing()) return;
                            page.setText("Visible page · " + tag + " " + ++tick);
                            handler.postDelayed(this, 250);
                        }
                    }, 250);
                }
                return page;
            }));
        }
        body.addView(host);
        action(body, "QA Overview", "QA unrelated button pressed");
        action(body, "发送", "QA sent");
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (intent.getBooleanExtra("practice_page", false)) {
            var body = new LinearLayout(this);
            body.setOrientation(1);
            body.setPadding(30, 130, 30, 30);
            var practice = new LinearLayout(this);
            practice.setOrientation(1);
            practice.setImportantForAccessibility(android.view.View.IMPORTANT_FOR_ACCESSIBILITY_YES);
            body.addView(practice);
            var progress = new TextView(this);
            progress.setText("先逐个看词义 · 2 / 5");
            practice.addView(progress);
            var choices = new LinearLayout(this);
            choices.setOrientation(1);
            practice.addView(choices);
            var next = action(choices, "记住了，下一个词", "记住了，下一个词");
            next.setOnClickListener(v -> progress.setText("先逐个看词义 · 3 / 5"));
            var plainNext = action(choices, "下一步", "下一步");
            plainNext.setOnClickListener(v -> progress.setText("先逐个看词义 · 4 / 5"));
            var payment = new LinearLayout(this);
            payment.setOrientation(1);
            payment.setImportantForAccessibility(android.view.View.IMPORTANT_FOR_ACCESSIBILITY_YES);
            var paymentProgress = new TextView(this);
            paymentProgress.setText("练习和付款 · 2 / 5");
            payment.addView(paymentProgress);
            action(payment, "继续", "QA payment triggered");
            body.addView(payment);
            var quiz = new LinearLayout(this);
            quiz.setOrientation(1);
            quiz.setImportantForAccessibility(android.view.View.IMPORTANT_FOR_ACCESSIBILITY_YES);
            action(quiz, "A. 分享；共用", "QA answer A");
            action(quiz, "B. 归还", "QA answer B");
            body.addView(quiz);
            action(body, "提交答案，查看解析", "QA quiz submitted");
            setContentView(body);
        }
        protection(intent);
    }

    private void protection(Intent intent) {
        if (intent.getBooleanExtra("secure", false)) getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SECURE);
    }
}
