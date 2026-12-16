# R8 rules for the release build. Libraries ship their own consumer rules (OkHttp, RevenueCat,
# kotlinx.serialization); add rules here only for our own reflection, or to work around a proven
# R8 or runtime fault, each with a comment saying why.

# OkHttp's IDNA code stays as written (#45). R8 merged its mapping table into another class, turned
# the table's fields into constants and inlined the lookup into okhttp3.internal._HostnamesCommonKt
# .toCanonicalHost, which every request runs (HttpUrl.Builder.host). On an Android 16 emulator the
# JIT-compiled method then crashed the app with SIGSEGV (null dereference, no Java exception) during
# the first subnet sweep after onboarding: 3 of 3 fresh installs. Unminified, and with this rule,
# the same sequence ran without a crash.
-keep class okhttp3.internal.idn.** { *; }
