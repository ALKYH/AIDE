# Shizuku constructs these by name outside the application process.
-keep class com.alky.aide.ProjectDeviceService { public <init>(); }
-keep class com.alky.aide.VirtualScreenService { public <init>(); }
-keep class com.alky.aide.VirtualScreenMain { public static void main(java.lang.String[]); }
# The isolated loader resolves this JNI owner and its entry point by name.
-keep class com.alky.aide.python.PythonService { *; }
# JNA binds native method names and reads structure fields via reflection.
-keep class com.sun.jna.** { *; }
-keep class org.vosk.** { *; }
-keepattributes Signature,InnerClasses,EnclosingMethod,*Annotation*

# Optional desktop JMX/Kerberos/AWT backends of JGit/JNA and unused Markwon
# image codecs. Leave missing-class checks active for all other dependencies.
-dontwarn com.caverock.androidsvg.SVG
-dontwarn com.caverock.androidsvg.SVGParseException
-dontwarn java.awt.Component
-dontwarn java.awt.GraphicsEnvironment
-dontwarn java.awt.HeadlessException
-dontwarn java.awt.Window
-dontwarn java.lang.management.ManagementFactory
-dontwarn java.lang.management.RuntimeMXBean
-dontwarn javax.management.InstanceAlreadyExistsException
-dontwarn javax.management.InstanceNotFoundException
-dontwarn javax.management.JMException
-dontwarn javax.management.MBeanRegistrationException
-dontwarn javax.management.MBeanServer
-dontwarn javax.management.MalformedObjectNameException
-dontwarn javax.management.NotCompliantMBeanException
-dontwarn javax.management.ObjectInstance
-dontwarn javax.management.ObjectName
-dontwarn org.ietf.jgss.GSSContext
-dontwarn org.ietf.jgss.GSSCredential
-dontwarn org.ietf.jgss.GSSException
-dontwarn org.ietf.jgss.GSSManager
-dontwarn org.ietf.jgss.GSSName
-dontwarn org.ietf.jgss.Oid
-dontwarn org.slf4j.impl.StaticLoggerBinder
-dontwarn pl.droidsonroids.gif.GifDrawable
# ResourceBundle and compiler factories are located via conventional names.
-keep class ** extends org.eclipse.jgit.nls.TranslationBundle { public <fields>; public <init>(); }
-keep class org.codehaus.janino.CompilerFactory { *; }
-keep class org.codehaus.commons.compiler.CompilerFactoryFactory { *; }
