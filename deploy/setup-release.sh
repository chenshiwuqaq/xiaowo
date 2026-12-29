#!/bin/bash
set -euo pipefail
cd /opt/xiaowo
test -L current && test -f current/app.jar
test "$(systemctl show -p User --value xiaowo)" = xiaowo
test "$(id -u)" = 0
pub="$1"
[[ "$pub" =~ ^ssh-ed25519\ [A-Za-z0-9+/=]+\ xiaowo-release$ ]]
if ! id xwship &>/dev/null; then
  useradd -r -M -U -d /var/lib/xwship -s /bin/sh xwship
fi
test "$(getent passwd xwship | cut -d: -f6)" = /var/lib/xwship
install -d -m 755 -o root -g root /var/lib/xwship /var/lib/xwship/.ssh
install -d -m 755 -o xwship -g xwship /opt/xiaowo/ci
install -m 644 -o root -g root /root/xiaowo_health.py /usr/local/lib/xiaowo_health.py
install -m 644 -o root -g root /root/receive.py /usr/local/lib/xiaowo-receive.py
python3 -m py_compile /usr/local/lib/xiaowo-receive.py
echo 'xwship ALL=(root) NOPASSWD: /usr/bin/systemctl restart xiaowo.service' > /root/xwship.sudo
visudo -cf /root/xwship.sudo
install -o root -g root -m 440 /root/xwship.sudo /etc/sudoers.d/xiaowo-release
if [ "$(readlink current)" != /opt/xiaowo/ci/active ]; then
  ln -sfnT "$(readlink -f current)" ci/active
  ln -s /opt/xiaowo/ci/active pending-ci
  mv -Tf pending-ci current
fi
test -f current/web/index.html
printf 'restrict,command="/usr/bin/python3 -I /usr/local/lib/xiaowo-receive.py" %s\n' "$pub" > /var/lib/xwship/.ssh/authorized_keys
chmod 644 /var/lib/xwship/.ssh/authorized_keys
sudo -u xwship SSH_ORIGINAL_COMMAND=check /usr/bin/python3 -I /usr/local/lib/xiaowo-receive.py
cut -d' ' -f1,2 /etc/ssh/ssh_host_ed25519_key.pub
