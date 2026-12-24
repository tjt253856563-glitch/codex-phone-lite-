// Exercise the same embedded interpreter and exception paths on the build host.
#include "lite.c"
#include <stdio.h>
#include <stdlib.h>
static jsize n(JNIEnv *env,jarray value){return strlen((char*)value);}
static jbyte *p(JNIEnv *env,jbyteArray v,jboolean *b){return (jbyte*)v;}
static void release(JNIEnv *env,jbyteArray a,jbyte *b,jint c){}
static unsigned char answer[65537];
static jbyteArray array(JNIEnv *env,jsize size){return (jbyteArray)answer;}
static void region(JNIEnv *env,jbyteArray a,jsize from,jsize size,const jbyte *b){memcpy(answer,b,size);}
int main(int argc,char**argv){
    if(argc!=4)return 2;
    static const struct JNINativeInterface_ table={.GetArrayLength=n,.GetByteArrayElements=p,.ReleaseByteArrayElements=release,
        .NewByteArray=array,.SetByteArrayRegion=region};
    JNIEnv handle=&table;
    Java_app_codexphonelite_PythonService_compute(&handle,NULL,(jbyteArray)argv[1],(jbyteArray)argv[2]);
    if(answer[0]==0)printf("%.*s",(int)count-1,answer+1);
    else printf("ERROR %d %.*s",answer[0],(int)count-1,answer+1);
    return answer[0]!=atoi(argv[3]);
}
