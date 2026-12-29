package android.content;
public class Context {
    public Context getApplicationContext() { return this; }
    public java.io.File getCacheDir() { return new java.io.File(System.getProperty("java.io.tmpdir"), "hubtest"); }
    public android.content.pm.PackageManager getPackageManager() { return new android.content.pm.PackageManager(); }
}
