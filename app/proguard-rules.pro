# ==========================================================================
# GhostLocation 混淆规则
#
# 设计原则：
#   1) Manifest 里声明的组件（Activity / Service / Receiver）由 AGP 自动 keep 类名，
#      系统要按名字实例化它们 —— 无需在此手写。
#   2) 除"被外部按名字调用"的部分外，自有代码全部混淆，保护核心 mock 机制。
#   3) 只 keep 真正会炸的点，不搞一刀切。
#
# ⚠️ 历史教训：这里曾经有一条 `-keep class com.ghostlocation.** { *; }`，
#    把我们自己的代码全量保留 ⇒ 构建形同虚设，线上包等于源码裸奔。
#    再加回去 = 取消全部保护。
# ==========================================================================

# ---------- 1. JNI / native ----------
# NativeInjector 通过 System.loadLibrary("ghostloc_injector_lib") 加载 so，
# JNI 按 "包名_类名_方法名" 解析入口。类名或 native 方法名被改 → 直接崩溃。
-keep class com.ghostlocation.NativeInjector { *; }
-keepclasseswithmembernames class com.ghostlocation.NativeInjector {
    native <methods>;
}

# ---------- 2. WebView JavaScript 接口 ----------
# assets/map.html 通过 AndroidInterface.onLocationSelected(...) 回调选点结果，
# 方法名是 JS 侧写死的字符串，必须原样保留。
-keep class com.ghostlocation.MapPickerActivity$MapJSInterface { *; }
-keepclassmembers class com.ghostlocation.MapPickerActivity$MapJSInterface {
    @android.webkit.JavascriptInterface <methods>;
}

# ---------- 3. XML 里 android:onClick 指定的点击方法 ----------
# 签名固定为 public void xxx(android.view.View)，混淆改名后点击会崩溃。
-keepclassmembers class * extends android.app.Activity {
    public void *(android.view.View);
}
-keepclassmembers class * extends androidx.appcompat.app.AppCompatActivity {
    public void *(android.view.View);
}

# ---------- 4. LSPosed hook 目标（hook 依赖类名/方法名，必须保留）----------
-keep class com.ghostlocation.lsposed.** { *; }

# ---------- 5. 自有代码：允许改名，但禁止删除 ----------
# ⚠️ 关键权衡：
#   纯 -keep（不带修饰）会把自有代码原样保留 ⇒ 等于没保护（历史教训）。
#   完全不 keep ⇒ R8 会"删代码"，实测删掉了 38 个自有类，其中包含
#     - DataTransferManager（数据导出/导入，SettingsActivity 里在调用）
#     - UpdateManager（检查更新，SettingsActivity 里在调用）
#     ⇒ 功能直接消失，正是"改完哪里用不了"的典型来源。
#   所以这里用 allowobfuscation：名字照常混淆（保护核心逻辑），
#   但类与成员一律不得移除（功能零丢失）。
-keep,allowobfuscation,allowoptimization class com.ghostlocation.** { *; }

# ---------- 6. 兜底：枚举与注解 ----------
-keepclassmembers class * extends java.lang.Enum {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
-keepattributes *Annotation*, InnerClasses, Signature, EnclosingMethod

# 注：刻意不 keep SourceFile / LineNumberTable —— 不保留源码行号，
# 增加逆向还原难度（未接崩溃上报，行号无诊断价值）。
