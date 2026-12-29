# The source is public, so names stay readable in crash reports. Only unused library code goes.
-dontobfuscate
-keepattributes Signature,InnerClasses,EnclosingMethod,*Annotation*,SourceFile,LineNumberTable

# Stored profiles and core configurations are read and written by field name.
-keep class com.v2ray.ang.** { *; }

# Called from native code.
-keep class go.** { *; }
-keep class libv2ray.** { *; }
-keep class org.amnezia.awg.** { *; }
