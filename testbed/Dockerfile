# Server for the automated tests: OpenSSH + Dropbear + telnetd + Mosh in the versions shipped with this Debian release.
ARG BASE
FROM ${BASE}
RUN export DEBIAN_FRONTEND=noninteractive; \
    grep -q bullseye /etc/os-release 2>/dev/null && sed -i /security/d /etc/apt/sources.list; \
    (apt-get update || true) && \
    for p in openssh-server dropbear mosh telnetd inetutils-telnetd busybox procps locales tmux; do \
      apt-get install -y --force-yes $p >/dev/null 2>&1 || apt-get install -y --allow-unauthenticated $p >/dev/null 2>&1 || echo "no package $p"; done; \
    useradd -m -s /bin/bash tester && echo 'tester:t2s-pass' | chpasswd && mkdir -p /var/run/sshd /etc/dropbear /home/tester/.ssh
COPY start.sh keys.pub /
RUN cp /keys.pub /home/tester/.ssh/authorized_keys && chown -R tester /home/tester/.ssh && chmod 700 /home/tester/.ssh && chmod 600 /home/tester/.ssh/authorized_keys && chmod +x /start.sh
CMD ["/start.sh"]
