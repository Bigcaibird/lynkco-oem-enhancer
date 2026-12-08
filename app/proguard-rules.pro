# 保守 R8 规则：仅裁剪未用代码与资源，不混淆、不优化，确保车机私有 SDK 反射与堆栈可读

-dontobfuscate
-dontoptimize

# 保留堆栈文件名、行号及反射/注解元数据
-keepattributes SourceFile,LineNumberTable
-keepattributes Signature,InnerClasses,EnclosingMethod,*Annotation*

# 保留本应用与车机私有 SDK 命名空间下的全部类与成员
-keep class com.cardesk.launcher.** { *; }
-keep class com.ecarx.** { *; }

# 保留反射/JNI/序列化入口
-keepclasseswithmembers class * {
    public static void main(java.lang.String[]);
}
-keepclasseswithmembernames class * {
    native <methods>;
}
-keepclassmembers class * implements android.os.Parcelable {
    public static final android.os.Parcelable$Creator *;
}
-keepclassmembers class * implements java.io.Serializable {
    static final long serialVersionUID;
    private static final java.io.ObjectStreamField[] serialPersistentFields;
    !static !transient <fields>;
    private void writeObject(java.io.ObjectOutputStream);
    private void readObject(java.io.ObjectInputStream);
    java.lang.Object writeReplace();
    java.lang.Object readResolve();
}
