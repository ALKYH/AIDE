package dev.aide.skytest;

import android.app.Activity;
import android.os.Bundle;
import android.view.*;
import android.widget.*;

// Deliberately no network, storage or other permissions. The bridge is only in debug builds.
public class Demo extends Activity {
    // The recovery test switches activities while a model response is in flight.
    public static class Details extends Demo {}
    private TextView status;
    private int count;

    public void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        // Keep the result and buttons outside the recording chip on edge-to-edge devices.
        panel.setFitsSystemWindows(true);
        panel.setPadding(8, 8, 8, 8);
        status = new TextView(this);
        status.setTextSize(16);
        status.setText(this instanceof Details ? "Details · Ready" : "Sky Test · Ready");
        panel.addView(status);
        Button counter = new Button(this);
        counter.setText("Count");
        counter.setOnClickListener(v -> status.setText("Count = " + (++count)));
        panel.addView(counter);
        EditText input = new EditText(this);
        input.setSingleLine();
        input.setHint("Test text");
        input.setBackgroundColor(0xffe4f0ec);
        input.setTextColor(0xff18332c);
        input.setHintTextColor(0xff42655a);
        input.setCursorVisible(false);
        input.setShowSoftInputOnFocus(false);
        panel.addView(input);
        Button apply = new Button(this);
        apply.setText("Apply");
        apply.setOnClickListener(v -> status.setText("Text = " + input.getText()));
        panel.addView(apply);
        Button secure = new Button(this);
        secure.setText("Secure");
        secure.setOnClickListener(v -> getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE));
        panel.addView(secure);
        for(int i=0;i<panel.getChildCount();i++) {
            TextView v=(TextView)panel.getChildAt(i);
            v.setTextSize(14);
            v.setPadding(8,0,8,0);
            v.setMinimumHeight(0);
            v.setMinHeight(0);
            v.setLayoutParams(new LinearLayout.LayoutParams(-1,(int)(25*getResources().getDisplayMetrics().density)));
        }
        ScrollView list = new ScrollView(this);
        LinearLayout items = new LinearLayout(this);
        items.setOrientation(LinearLayout.VERTICAL);
        for (int i=0; i<50; i++) {
            TextView row = new TextView(this);
            row.setText("Row " + i);
            row.setTextSize(20);
            row.setPadding(16, 32, 16, 32);
            items.addView(row);
        }
        list.addView(items);
        list.setOnScrollChangeListener((v,x,y,oldX,oldY) -> {
            status.setText("Scroll = " + y);
            // A deterministic, large visual transition for the in-flight refresh test.
            list.setBackgroundColor(y > 0 ? 0xffa3cee3 : 0x00000000);
        });
        panel.addView(list, -1, -1);
        if (android.os.Build.VERSION.SDK_INT < 30 || !getIntent().getBooleanExtra("edges", false)) {
            setContentView(panel);
            return;
        }
        FrameLayout edges = new FrameLayout(this);
        edges.addView(panel);
        int[] sides = {Gravity.CENTER_VERTICAL | Gravity.LEFT, Gravity.CENTER_VERTICAL | Gravity.RIGHT,
            Gravity.TOP | Gravity.CENTER_HORIZONTAL, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL};
        String[] labels = {"LeftEdge", "RightEdge", "TopEdge", "BottomEdge"};
        for (int i = 0; i < sides.length; i++) {
            String label = labels[i];
            View edge = new View(this);
            edge.setBackgroundColor(0xff008577);
            edge.setContentDescription(label);
            edge.setOnClickListener(v -> status.setText(label + " = " + (++count)));
            edges.addView(edge, new FrameLayout.LayoutParams(i < 2 ? 8 : 180, i < 2 ? 140 : 12, sides[i]));
        }
        edges.setOnApplyWindowInsetsListener((v, insets) -> {
            android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars());
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });
        setContentView(edges);
    }

    @Override public void onBackPressed() { status.setText("Back received"); }
}
