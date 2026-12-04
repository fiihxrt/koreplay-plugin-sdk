# Session builds these classes by name using getDeclaredConstructor().newInstance().
# compileJsch supplies only the JCE implementations reached by the Android profile.
-keep class com.github.tvbox.osc.mobile.ext.ssh.transport.jsch.jce.** { <init>(); }
-keep class com.github.tvbox.osc.mobile.ext.ssh.transport.jsch.DHEC256 { <init>(); }
-keep class com.github.tvbox.osc.mobile.ext.ssh.transport.jsch.UserAuthNone { <init>(); }
-keep class com.github.tvbox.osc.mobile.ext.ssh.transport.jsch.UserAuthPassword { <init>(); }
