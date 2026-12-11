# 0.10.0 release 混淆规则
#
# Compose / Coil / AndroidX 都自带 consumer rules，正常情况下这里不需要再写规则。
# 只保留 App 入口类：Activity 虽然会被 manifest 规则保留，但显式写出无参构造，
# 避免个别 R8 版本在 shrink 时把系统反射创建的入口裁掉。
-keep class com.nanji.comfyworkbench.MainActivity { <init>(); }

# 崩溃日志里保留源文件名与行号（release 也能定位到具体行）
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
