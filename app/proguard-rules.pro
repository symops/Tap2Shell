# JSch создаёт алгоритмы по именам классов
-keep class com.jcraft.jsch.** { *; }
-dontwarn com.jcraft.jsch.**
-dontwarn org.bouncycastle.**
-dontwarn org.newsclub.**
-dontwarn org.slf4j.**
-dontwarn org.apache.logging.**
-dontwarn org.ietf.jgss.**
-dontwarn com.sun.jna.**
-keepclasseswithmembernames class * { native <methods>; }
