# Classes named in the manifest are kept by the Android plugin. Keep the rest of Phone Agent's own code readable
# in crash logs and traces.
-keep class app.phoneagent.** { *; }
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# Credential Manager finds its Play services provider by name (google sign-in).
-if class androidx.credentials.CredentialManager
-keep class androidx.credentials.playservices.** { *; }
