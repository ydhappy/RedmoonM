# 난독화를 켤 때를 위한 규칙. 현재 release는 minify 비활성.
-keep class m.eldarn.client.protocol.** { *; }
-dontwarn okhttp3.**
-dontwarn okio.**
