#include "native/core/xdvdfs.h"
#include "hle_test.h"

void nc_log(const char *tag, const char *fmt, ...) {}

static bool count_entry(void *ctx, const uint8_t *entry)
{
    (*(unsigned *)ctx)++;
    return false;
}

static void deep_directory(void)
{
    uint8_t table[2 * NC_XDVDFS_SECTOR];
    memset(table, 0xff, sizeof(table));
    /* 80 linked 16-byte entries, the last linking back, plus one unlinked. */
    for (unsigned i = 0; i < 81; i++) {
        uint8_t *e = table + (i == 80 ? NC_XDVDFS_SECTOR : i * 16);
        memset(e, 0, 16);
        nc_wr16(e + 2, i < 79 ? 4 * (i + 1) : 4);
        e[13] = 1;
        e[14] = 'a';
    }
    unsigned count = 0;
    nc_disc_dir_each(table, sizeof(table), count_entry, &count);
    HT_EQ_U32(count, 81);
}

int main(void)
{
    HT_RUN(deep_directory);
    HT_DONE();
}
