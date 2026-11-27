package com.alky.aide

import com.android.dx.command.dexer.Main
import org.codehaus.janino.SimpleCompiler
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

fun nativeDex(source: File, directory: File): File {
    val compiler = SimpleCompiler()
    compiler.setParentClassLoader(Workspace::class.java.classLoader)
    compiler.setTargetVersion(8)
    source.reader().use { compiler.cook(source.name, it) }
    require("dev.local.preview.Screen" in compiler.bytecodes) { "入口必须是 dev.local.preview.Screen" }
    val classes = File(directory,"input.jar")
    ZipOutputStream(classes.outputStream()).use { zip ->
        compiler.bytecodes.forEach { (name,bytes) ->
            zip.putNextEntry(ZipEntry(name.replace('.','/') + ".class"))
            zip.write(bytes)
            zip.closeEntry()
        }
    }
    val dex = File(directory,"compiled.dex")
    val args = Main.Arguments().apply {
        outName = dex.path
        fileNames = arrayOf(classes.path)
        minSdkVersion = 29
        makeOptionsObjects()
    }
    check(Main.run(args)==0) { "DEX 编译失败" }
    return dex
}

val nativeStarter = """
package dev.local.preview;
import android.app.Activity;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

public class Screen {
    private static int count;
    public static void render(Activity activity) {
        count = 0;
        LinearLayout layout = new LinearLayout(activity);
        layout.setOrientation(1);
        layout.setGravity(Gravity.CENTER);
        final TextView value = new TextView(activity);
        value.setTextSize(32);
        value.setText("0");
        Button button = new Button(activity);
        button.setText("记录一次");
        button.setOnClickListener(new android.view.View.OnClickListener() {
            @Override public void onClick(android.view.View v) {
                count++;
                value.setText(Integer.toString(count));
            }
        });
        layout.addView(value);
        layout.addView(button);
        activity.setContentView(layout);
    }
}
""".trimIndent()
