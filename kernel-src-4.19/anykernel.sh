### AnyKernel3 Ramdisk Mod Script
## osm0sis @ xda-developers

### AnyKernel setup
# global properties
properties() { '
kernel.string=Nyx Kernel 4.19.325 (experimental, chopin)
do.devicecheck=1
do.modules=0
do.systemless=1
do.cleanup=1
do.cleanuponabort=0
device.name1=chopin
supported.versions=13
supported.patchlevels=
supported.vendorpatchlevels=
'; } # end properties

# boot shell variables
BLOCK=boot;
IS_SLOT_DEVICE=auto;
RAMDISK_COMPRESSION=auto;
PATCH_VBMETA_FLAG=auto;
NO_BLOCK_DISPLAY=1;

# import functions/variables and setup patching - see for reference (DO NOT REMOVE)
. tools/ak3-core.sh;

ui_print " ";
ui_print "  N Y X   K E R N E L";
ui_print "  chopin  -  Linux 4.19.325";
ui_print "  SukiSU-Nova + SUSFS v2.4.0";
ui_print "  experimental / unbooted port";
ui_print "  ---------------------------------";
ui_print "  WARNING: this 4.19 port has not been boot-tested.";
ui_print "  Back up boot before flashing. Do not flash on a locked bootloader.";
ui_print " ";
ui_print "  [1/2] Unpacking boot image...";
split_boot;

ui_print "  [2/2] Flashing kernel + dtb...";
flash_boot;

ui_print " ";
ui_print "  Done. Reboot to test.";
ui_print " ";
## end boot install
