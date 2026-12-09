# GeckoView greift per JNI und Reflexion auf eigene Klassen zu. Die mitgelieferten Regeln der
# Bibliothek decken das ab; zur Sicherheit bleibt GeckoView komplett erhalten (kostet nur wenig Platz,
# verhindert aber Abstürze beim Start, die auf der Uhr schwer zu analysieren wären).
-keep class org.mozilla.gecko.** { *; }
-keep class org.mozilla.geckoview.** { *; }
-dontwarn org.mozilla.**

# Optionale Abhängigkeiten von Bibliotheken, die zur Laufzeit nicht gebraucht werden.
-dontwarn javax.annotation.**
-dontwarn org.checkerframework.**
-dontwarn com.google.errorprone.annotations.**

# Fehlende optionale Klassen sollen den Release-Build nicht abbrechen.
# Falls R8 trotzdem meckert: app/build/outputs/mapping/*/missing_rules.txt hier ergänzen.
-ignorewarnings

# Log-Aufrufe in Release-Builds entfernen.
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
}
