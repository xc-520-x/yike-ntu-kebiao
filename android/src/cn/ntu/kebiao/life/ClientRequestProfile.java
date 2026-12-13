package cn.ntu.kebiao.life;

/** Reference protocol metadata, separate from this APK's real package/signing identity. */
final class ClientRequestProfile {
    static final String VERSION="0.2.5";
    static String referenceUserAgent(String version,String referencePackage,int referenceBuild,String androidRelease){
        String value="QEUser/"+version+" ("+referencePackage+"; build:"+referenceBuild+"; Android "+androidRelease+
            "; userChannel:android_app; version:"+version+") OkHttp/4.12.0";
        return headerSafe(value);
    }
    static String actualClient(String packageName){return headerSafe(packageName+"/"+VERSION);}
    static String headerSafe(String value){
        StringBuilder out=new StringBuilder(value.length());
        for(int i=0;i<value.length();i++){char c=value.charAt(i);out.append(c>=32&&c<=126?c:'?');}
        return out.toString();
    }
}
