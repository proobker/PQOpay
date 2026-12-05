# ML-DSA lives in BouncyCastle's lightweight API, which R8 can otherwise strip.
-keep class org.bouncycastle.pqc.crypto.mldsa.** { *; }
-keep class org.bouncycastle.crypto.digests.SHA3Digest { *; }
-dontwarn org.bouncycastle.**
