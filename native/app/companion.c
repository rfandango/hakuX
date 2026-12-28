/*
 * hakuX native core, app front end — the running title's memory for the
 * second screen's companion (companion/CompanionPanel.kt). Reads only, from
 * the UI thread while the guest runs: through the RAM view outside the guest
 * space, which is never protected, so a page the HLE guards doesn't fault
 * and its tracking sees nothing. A page's bytes can be from two moments; the
 * readers check that what they read holds together.
 */
#include "native/app/app.h"
#include "native/core/core.h"

#include <jni.h>

#define EXPORT __attribute__((visibility("default")))

/* The title ID << 32 | the time its executable was built; 0: none runs. */
EXPORT JNIEXPORT jlong JNICALL Java_com_rfandango_haku_1x_companion_GuestBridge_nativeTitle(JNIEnv *env, jclass cls)
{
    const NcCore *c = nc_app_running_core();
    if (!c) {
        return 0;
    }
    return (jlong)((uint64_t)c->xbe.info.title_id << 32 | c->xbe.info.timedate);
}

EXPORT JNIEXPORT jboolean JNICALL Java_com_rfandango_haku_1x_companion_GuestBridge_nativeReadPage(
    JNIEnv *env, jclass cls, jint va, jbyteArray into)
{
    const NcCore *c = nc_app_running_core();
    if (!c || (*env)->GetArrayLength(env, into) < (jsize)NC_PAGE) {
        return JNI_FALSE;
    }
    const uint32_t pa = nc_vm_phys(&c->vm, (uint32_t)va & ~(uint32_t)(NC_PAGE - 1));
    if (pa >= c->vm.ram_size || c->vm.ram_size - pa < NC_PAGE) {
        return JNI_FALSE;
    }
    (*env)->SetByteArrayRegion(env, into, 0, NC_PAGE, (const jbyte *)(c->vm.phys + pa));
    return JNI_TRUE;
}
