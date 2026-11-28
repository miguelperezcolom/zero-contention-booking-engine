#!/usr/bin/env bash
# Writes Raspberry Pi OS Lite (32-bit, cloud-init based, e.g. Trixie) to an SD card on macOS and
# preconfigures a headless first boot: hostname, one user with an SSH key (no password), SSH on.
# Networking: plug the board into the router with a cable (DHCP).
#
#   sudo scripts/flash-pi.sh <raspios-lite-armhf.img.xz> <diskN> <ssh-public-key> [hostname] [user]
#   sudo scripts/flash-pi.sh /path/2026-10-06-raspios-trixie-armhf-lite.img.xz disk17 ~/.ssh/id_ed25519.pub zcbe-pi pi
#
# Safety: refuses any disk that is not the SD card reader (protocol Secure Digital, removable,
# not virtual) or is larger than 256 GB. ERASES THE WHOLE CARD.
set -euo pipefail
export PATH="/opt/homebrew/bin:/usr/local/bin:$PATH"   # xz from Homebrew when run under sudo

img="${1:?image .img.xz}"
disk="${2:?disk identifier, e.g. disk17}"
key="${3:?ssh public key file}"
host="${4:-zcbe-pi}"
user="${5:-pi}"

fail() { echo "ERROR: $*" >&2; exit 1; }

[[ $EUID -eq 0 ]] || fail "run with sudo (raw disk writes need root)"
[[ -f "$img" ]] || fail "image not found: $img"
[[ -f "$key" ]] || fail "ssh public key not found: $key"
[[ "$disk" =~ ^disk[0-9]+$ ]] || fail "disk must look like disk17"

info="$(diskutil info "$disk")" || fail "unknown disk $disk"
grep -Eq "Protocol: +Secure Digital" <<<"$info" || fail "$disk is not an SD card"
grep -Eq "Removable Media: +Removable" <<<"$info" || fail "$disk is not removable media"
grep -Eq "Virtual: +No" <<<"$info" || fail "$disk is virtual"
bytes="$(sed -nE 's/.*Disk Size:.*\(([0-9]+) Bytes\).*/\1/p' <<<"$info")"
(( bytes > 0 && bytes <= 256000000000 )) || fail "unexpected size for $disk: $bytes bytes"

echo "About to ERASE /dev/$disk ($(grep -E 'Media Name' <<<"$info" | sed 's/.*: *//'), $((bytes / 1000000000)) GB)"
echo "Image: $img"
read -r -p "Type ERASE to continue: " answer
[[ "$answer" == "ERASE" ]] || fail "aborted"

diskutil unmountDisk "/dev/$disk"
echo "Writing (a few minutes)..."
xz -dc "$img" | dd of="/dev/r$disk" bs=4m status=progress
sync

# macOS mounts the FAT boot partition (bootfs) after the write
diskutil mountDisk "/dev/$disk" >/dev/null 2>&1 || true
boot=""
for _ in $(seq 1 30); do
  boot="$(diskutil info "${disk}s1" 2>/dev/null | sed -nE 's/.*Mount Point: +(.+)$/\1/p')"
  [[ -n "$boot" && -f "$boot/meta-data" ]] && break
  sleep 1
done
[[ -n "$boot" && -f "$boot/meta-data" ]] || fail "boot partition not mounted or not a cloud-init image"

pubkey="$(tr -d '\n' < "$key")"
cat > "$boot/user-data" <<EOF
#cloud-config
hostname: $host
manage_etc_hosts: true

users:
  - name: $user
    groups: [adm, sudo, video, plugdev, users, netdev]
    shell: /bin/bash
    sudo: ALL=(ALL) NOPASSWD:ALL
    lock_passwd: true
    ssh_authorized_keys:
      - $pubkey

ssh_pwauth: false

runcmd:
  - [systemctl, enable, --now, ssh]
EOF

sync
diskutil eject "/dev/$disk"
echo "Done. Move the card to the Pi, plug Ethernet + power, then: ssh $user@$host.local"
