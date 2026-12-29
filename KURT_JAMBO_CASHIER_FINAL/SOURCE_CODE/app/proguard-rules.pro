# Preserve obfuscated stack trace line numbers without exposing original source filenames.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Preserve enum constants persisted by name in Room SQLite, encrypted SharedPreferences, and CSV exports.
# Standard proguard-android-optimize.txt covers values()/valueOf(String); keep enum fields explicitly
# so Kotlin enum.name/entries deserialization remains stable across R8 versions.
-keepclassmembers,allowoptimization enum com.example.domain.auth.SessionSource {
    <fields>;
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
-keepclassmembers,allowoptimization enum com.example.domain.sync.BusinessVerificationStatus {
    <fields>;
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
-keepclassmembers,allowoptimization enum com.example.domain.staff.ShiftStatus {
    <fields>;
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
-keepclassmembers,allowoptimization enum com.example.domain.payment.PaymentMethod {
    <fields>;
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
-keepclassmembers,allowoptimization enum com.example.domain.payment.SaleStatus {
    <fields>;
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
-keepclassmembers,allowoptimization enum com.example.domain.payment.SyncOutboxStatus {
    <fields>;
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
-keepclassmembers,allowoptimization enum com.example.domain.payment.PaymentStatus {
    <fields>;
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
-keepclassmembers,allowoptimization enum com.example.domain.finance.FinancialRoundingMode {
    <fields>;
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
-keepclassmembers,allowoptimization enum com.example.domain.finance.TaxMode {
    <fields>;
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
-keepclassmembers,allowoptimization enum com.example.domain.reporting.TrendGranularity {
    <fields>;
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
-keepclassmembers,allowoptimization enum com.example.data.sync.v2.OwnerV2DeviceStatus {
    <fields>;
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

