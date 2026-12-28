#!/bin/sh
# 22: OpenSSH, 2222: Dropbear, 23: telnetd, 2201: OpenSSH with SSH-1 only, or without the SFTP program if SSH-1 is no longer supported
[ -f /etc/ssh/ssh_host_rsa_key ] || ssh-keygen -A 2>/dev/null
SFTP=$(ls /usr/lib/openssh/sftp-server /usr/lib/sftp-server 2>/dev/null | head -1)
printf 'Port 22\nPasswordAuthentication yes\nPubkeyAuthentication yes\nUsePAM yes\nUsePrivilegeSeparation no\nAcceptEnv LANG LC_*\nSubsystem sftp %s\nMaxStartups 100\n' "$SFTP" > /tmp/cfg
for k in rsa dsa ecdsa ed25519; do [ -f /etc/ssh/ssh_host_${k}_key ] && [ $k != dsa ] && echo "HostKey /etc/ssh/ssh_host_${k}_key"; done >> /tmp/cfg
/usr/sbin/sshd -t -f /tmp/cfg 2>/dev/null || sed -i '/UsePrivilegeSeparation/d' /tmp/cfg
/usr/sbin/sshd -f /tmp/cfg
if ssh-keygen -q -t rsa1 -N '' -f /tmp/v1 2>/dev/null; then printf 'Port 2201\nProtocol 1\nHostKey /tmp/v1\nPidFile none\n' > /tmp/cfg1; /usr/sbin/sshd -f /tmp/cfg1
else sed -e 's/^Port .*/Port 2201/' -e 's|^Subsystem.*|Subsystem sftp /no/sftp-server|' /tmp/cfg > /tmp/cfg2; echo 'PidFile none' >> /tmp/cfg2; /usr/sbin/sshd -f /tmp/cfg2; fi
command -v dropbear >/dev/null && {
  command -v dropbearkey >/dev/null && { [ -f /etc/dropbear/dropbear_rsa_host_key ] || dropbearkey -t rsa -s 2048 -f /etc/dropbear/dropbear_rsa_host_key; } >/dev/null 2>&1
  dropbear -p 2222; }
T=$(ls /usr/sbin/in.telnetd /usr/sbin/telnetd /usr/lib/inetutils/telnetd 2>/dev/null | head -1)
if [ -n "$T" ]; then
  python3 -c 0 2>/dev/null; cat > /tmp/serve.pl <<P
use IO::Socket::INET; \$SIG{CHLD}='IGNORE';
\$s=IO::Socket::INET->new(LocalPort=>23,Listen=>50,ReuseAddr=>1) or die;
while(\$c=\$s->accept){ if(!fork){ open(STDIN,'<&',\$c);open(STDOUT,'>&',\$c);open(STDERR,'>&',\$c); exec('$T'); } close \$c }
P
  perl /tmp/serve.pl &
fi
{ /usr/sbin/sshd -V 2>&1 | grep -i openssh || dpkg-query -W -f 'OpenSSH ${Version}\n' openssh-server; dropbear -V 2>&1; mosh-server --version 2>/dev/null | head -1; echo "telnetd $T"; } 
exec sleep infinity
