#!/system/bin/sh
# No pipe in this script crosses the USB connection. Neither tar ever writes to shared storage.
set -eu
set -o pipefail
old=com.hermes.chat
new=com.javerwu.hermes
run-as $new sh -c 'umask 077; mkdir -p no_backup/legacy; test ! -e no_backup/legacy/ready'
run-as $old sh -c '
  test -s shared_prefs/hermes_settings.xml && test -s databases/hermes_chat.db || exit 20
  set -- shared_prefs/hermes_settings.xml databases/hermes_chat.db
  if test -f databases/hermes_chat.db-wal; then set -- "$@" databases/hermes_chat.db-wal; fi
  if test -f databases/hermes_chat.db-journal; then set -- "$@" databases/hermes_chat.db-journal; fi
  if test -d files/hermes_attachments; then set -- "$@" files/hermes_attachments; fi
  tar -cf - "$@" 2>/dev/null
' | run-as $new sh -c 'umask 077; cd no_backup/legacy || exit 22
  if tar --help 2>&1 | grep -q "Ignore owner"; then
    tar -xof - 2>/dev/null
  else
    tar -xf - 2>extract.status || {
        test -s extract.status && ! grep -v "^tar: chown .*: Operation not permitted$" extract.status | grep -q . || exit 23
    }
  fi
'
run-as $new sh -c 'cd no_backup/legacy && test -s shared_prefs/hermes_settings.xml && test -s databases/hermes_chat.db && touch ready'
echo snapshot-prepared
