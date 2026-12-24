// This binary is loaded only by a new Android isolated process for one job.
#include <jni.h>
#include <string.h>
#include "py/runtime.h"
#include "py/compile.h"
#include "py/stackctrl.h"
#include "py/mphal.h"
#include "port/micropython_embed.h"
static uint64_t heap[4*1024*1024/8];
static unsigned char out[65537];
static size_t count;
void mp_hal_stdout_tx_strn_cooked(const char *str, size_t len) {
    if(len>sizeof(out)-count) {out[0]=2; return;}
    memcpy(out+count,str,len);
    count+=len;
}
JNIEXPORT jbyteArray JNICALL Java_app_codexphonelite_PythonService_compute(JNIEnv *env,jclass cls,jbyteArray code,jbyteArray data) {
    int top;
    count=1;
    out[0]=0;
    jsize n=(*env)->GetArrayLength(env,code);
    jsize d=(*env)->GetArrayLength(env,data);
    jbyte *src=(*env)->GetByteArrayElements(env,code,NULL);
    jbyte *value=(*env)->GetByteArrayElements(env,data,NULL);
    if(!src||!value)return NULL;
    mp_embed_init(heap,sizeof(heap),&top);
    mp_stack_set_limit(192*1024);
    nlr_buf_t nlr;
    if (nlr_push(&nlr)==0) {
        mp_store_global(qstr_from_str("data"),mp_obj_new_str((char*)value,d));
        mp_lexer_t *lex=mp_lexer_new_from_str_len(MP_QSTR__lt_stdin_gt_,(char*)src,n,0);
        qstr source=lex->source_name;
        mp_parse_tree_t tree=mp_parse(lex,MP_PARSE_FILE_INPUT);
        mp_obj_t fn=mp_compile(&tree,source,false);
        mp_call_function_0(fn);
        nlr_pop();
    } else {
        out[0]=1;
        count=1;
        mp_obj_print_exception(&mp_plat_print,(mp_obj_t)nlr.ret_val);
    }
    mp_embed_deinit();
    (*env)->ReleaseByteArrayElements(env,code,src,JNI_ABORT);
    (*env)->ReleaseByteArrayElements(env,data,value,JNI_ABORT);
    jbyteArray result=(*env)->NewByteArray(env,count);
    if(result)(*env)->SetByteArrayRegion(env,result,0,count,(jbyte*)out);
    return result;
}
