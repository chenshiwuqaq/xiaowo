#!/bin/bash
# On the production host only. Keep dumps in /root; never print SQL rows, credentials or private keys.
set -euo pipefail
umask 077
cd "$(dirname "$0")"
[[ $(id -u) = 0 && ( $1 = rehearse || $1 = apply ) ]]
[[ -s 12_windows_sync.sql && -s 13_recovery.sql && -s receive.py && -s xiaowo_health.py ]]
exec 9</opt/xiaowo/ci/lock
flock -n 9
[[ $(readlink /opt/xiaowo/current) = /opt/xiaowo/ci/active ]]
systemctl is-active --quiet xiaowo
systemctl is-active --quiet xiaowo-renew.timer
nginx -t
python3 -I -B -c 'import sys,pathlib; sys.path.insert(0,".");import xiaowo_health as h; h.verify_release(pathlib.Path("/opt/xiaowo/current"),2)'
db=(mysql --defaults-file=/etc/mysql/debian.cnf --protocol=socket --default-character-set=utf8mb4 -NB)
dump=(mysqldump --defaults-file=/etc/mysql/debian.cnf --protocol=socket --single-transaction --hex-blob --no-tablespaces --set-gtid-purged=OFF --skip-add-drop-table --skip-comments --order-by-primary)
query(){ "${db[@]}" "$1" -e "$2"; }
[[ $(query xiaowo 'SELECT @@binlog_format') = ROW ]]
[[ $(query xiaowo "SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=database() AND ((table_name='mn_note' AND column_name IN ('note_uid','revision')) OR (table_name='mn_user' AND column_name IN ('recovery_hash','session_version')))") = 0 ]]
[[ $(query xiaowo "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=database() AND (table_name LIKE 'mn_sync_%' OR table_name IN ('mn_writing_event','mn_writing_day') OR engine!='InnoDB')") = 0 ]]
backup=$(mktemp -d /root/xiaowo-upgrade.XXXXXXXX)
shadow=xw_rehearse_${backup##*.}
[[ $shadow =~ ^xw_rehearse_[[:alnum:]]{8}$ ]]
# Ubuntu MySQL 8.0 ROW replication. The expression default keeps pre-v1 inserts working during the cutover.
upgrade(){
  sed 's/MODIFY note_uid CHAR(36) NOT NULL,/MODIFY note_uid CHAR(36) NOT NULL DEFAULT (UUID()),/' 12_windows_sync.sql | "${db[@]}" "$1"
  "${db[@]}" "$1" <13_recovery.sql
  [[ $(query "$1" 'SELECT COUNT(*)=COUNT(DISTINCT note_uid) AND COUNT(*)=COUNT(IF(revision=1,1,NULL)) FROM mn_note') = 1 ]]
  [[ $(query "$1" 'SELECT COUNT(*) FROM mn_user WHERE session_version<>0 OR recovery_hash IS NOT NULL') = 0 ]]
  [[ $(query "$1" "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=database() AND table_name IN ('mn_sync_state','mn_sync_change','mn_sync_receipt','mn_writing_day','mn_writing_event','mn_sync_asset')") = 6 ]]
}
snapshot(){
  "${dump[@]}" xiaowo >"$backup/$1.sql"
  test -s "$backup/$1.sql"
  sha256sum "$backup/$1.sql" >"$backup/$1.sha256"
  sha256sum --check --quiet "$backup/$1.sha256"
}
# Compare the original columns on the server only. No plaintext leaves this host.
fingerprint(){
  local name cols
  for name in mn_note mn_user; do
    cols=$(query "$1" "SELECT GROUP_CONCAT(CONCAT(CHAR(96),column_name,CHAR(96)) ORDER BY ordinal_position) FROM information_schema.columns WHERE table_schema=database() AND table_name='$name' AND column_name NOT IN ('note_uid','revision','recovery_hash','recovery_attempts','recovery_until','recovery_question','session_version')")
    [[ -n $cols && ${#cols} -lt 1024 ]]
    query "$1" "SELECT $cols FROM $name ORDER BY id" | sha256sum
  done
}
snapshot rehearsal
query xiaowo "CREATE DATABASE $shadow CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci"
"${db[@]}" "$shadow" <"$backup/rehearsal.sql" 2>"$backup/restore.log"
"${dump[@]}" "$shadow" | cmp - "$backup/rehearsal.sql"
before=$(fingerprint "$shadow")
upgrade "$shadow"
[[ $before = "$(fingerprint "$shadow")" ]]
query xiaowo "DROP DATABASE $shadow"
echo "RESTORE_AND_MIGRATION_OK $backup"
[[ $1 = apply ]] || exit 0
cp -p /usr/local/lib/xiaowo-receive.py "$backup/receiver.py"
cp -p /etc/nginx/conf.d/xiaowo.conf "$backup/site.conf"
readlink -f /opt/xiaowo/current >"$backup/previous"
# These modules are read by the unprivileged receiver. The SSH ACL and sudo rules do not change.
install -m 644 -o root -g root xiaowo_health.py /usr/local/lib/xiaowo_health.py
install -m 644 -o root -g root receive.py /usr/local/lib/xiaowo-receive.py
systemctl stop xiaowo
trap 'systemctl start xiaowo' EXIT
snapshot production
before=$(fingerprint xiaowo)
upgrade xiaowo
[[ $before = "$(fingerprint xiaowo)" ]]
systemctl start xiaowo
trap - EXIT
python3 -I -B -c 'import sys,pathlib; sys.path.insert(0,".");import xiaowo_health as h; h.verify_release(pathlib.Path("/opt/xiaowo/current"))'
flock -u 9
sudo -u xwship SSH_ORIGINAL_COMMAND=check /usr/bin/python3 -I -B /usr/local/lib/xiaowo-receive.py
echo "MIGRATED_ORIGINAL_COLUMNS_VERIFIED_HTTPS_OK $backup"
