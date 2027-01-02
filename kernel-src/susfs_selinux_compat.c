// SPDX-License-Identifier: GPL-2.0
/*
 * SUSFS <-> KSU SELinux helpers for SukiSU-Nova main on Linux 4.14.
 * Based on the helper block that lived in SukiSU-Nova builtin-new's selinux.c.
 * The SUSFS VFS hooks and fs/susfs.c expect these symbols when
 * CONFIG_KSU_SUSFS is enabled.
 */
#include <linux/cred.h>
#include <linux/security.h>
#include <linux/string.h>
#include <linux/version.h>

#include "selinux.h"
#include "objsec.h"
#include "klog.h" // IWYU pragma: keep

#ifdef CONFIG_KSU_SUSFS

#define KERNEL_ZYGOTE_NEXT_DOMAIN "u:r:zygote_next:s0"
#define KERNEL_PRIV_APP_DOMAIN "u:r:priv_app:s0:c512,c768"

u32 susfs_ksu_sid __read_mostly = 0;
u32 susfs_init_sid __read_mostly = 0;
u32 susfs_zygote_sid __read_mostly = 0;
u32 susfs_zygote_next_sid __read_mostly = 0;
u32 susfs_priv_app_sid __read_mostly = 0;

static inline void susfs_set_sid(const char *secctx_name, u32 *out_sid)
{
    int err;

    if (!secctx_name || !out_sid) {
        pr_err("secctx_name || out_sid is NULL\n");
        return;
    }

    err = security_secctx_to_secid(secctx_name, strlen(secctx_name), out_sid);
    if (err) {
        pr_err("failed setting sid for '%s', err: %d\n", secctx_name, err);
        return;
    }
    pr_info("sid '%u' is set for secctx_name '%s'\n", *out_sid, secctx_name);
}

bool susfs_is_sid_equal(const struct cred *cred, u32 sid2)
{
#if LINUX_VERSION_CODE < KERNEL_VERSION(6, 18, 0)
    const struct task_security_struct *tsec = selinux_cred(cred);
#else
    const struct cred_security_struct *tsec = selinux_cred(cred);
#endif

    if (!tsec)
        return false;

    return tsec->sid == sid2;
}

static inline u32 susfs_current_sid(void)
{
    const struct cred *cred = current_cred();
#if LINUX_VERSION_CODE < KERNEL_VERSION(6, 18, 0)
    const struct task_security_struct *tsec = selinux_cred(cred);
#else
    const struct cred_security_struct *tsec = selinux_cred(cred);
#endif

    return tsec ? tsec->sid : 0;
}

u32 susfs_get_sid_from_name(const char *secctx_name)
{
    u32 out_sid = 0;
    int err;

    if (!secctx_name) {
        pr_err("secctx_name is NULL\n");
        return 0;
    }

    err = security_secctx_to_secid(secctx_name, strlen(secctx_name), &out_sid);
    if (err) {
        pr_err("failed getting sid from secctx_name: %s, err: %d\n", secctx_name, err);
        return 0;
    }
    return out_sid;
}

u32 susfs_get_current_sid(void)
{
    return susfs_current_sid();
}

bool susfs_is_current_zygote_domain(void)
{
    return unlikely(susfs_current_sid() == susfs_zygote_sid);
}

bool susfs_is_current_zygote_next_domain(void)
{
    return unlikely(susfs_current_sid() == susfs_zygote_next_sid);
}

bool susfs_is_current_ksu_domain(void)
{
    return unlikely(susfs_current_sid() == susfs_ksu_sid);
}

bool susfs_is_current_init_domain(void)
{
    return unlikely(susfs_current_sid() == susfs_init_sid);
}

void susfs_set_batch_sid(void)
{
    susfs_set_sid(ZYGOTE_CONTEXT, &susfs_zygote_sid);
    susfs_set_sid(KERNEL_ZYGOTE_NEXT_DOMAIN, &susfs_zygote_next_sid);
    susfs_set_sid(KERNEL_SU_CONTEXT, &susfs_ksu_sid);
    susfs_set_sid(INIT_CONTEXT, &susfs_init_sid);
    susfs_set_sid(KERNEL_PRIV_APP_DOMAIN, &susfs_priv_app_sid);
}

#endif /* CONFIG_KSU_SUSFS */
