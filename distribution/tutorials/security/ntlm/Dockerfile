# Apache web server with NTLM authentication. For demos only.
FROM debian:bookworm-slim

RUN apt-get update \
 && apt-get install -y --no-install-recommends apache2 libapache2-mod-auth-gssapi gss-ntlmssp \
 && rm -rf /var/lib/apt/lists/*

COPY users.txt /etc/apache2/ntlm-users.txt
COPY ntlm.conf /etc/apache2/conf-enabled/ntlm.conf

# LM_COMPAT_LEVEL=2: The server sends no target information, so Membrane answers with
# NTLMv1 session security, which the default level 3 rejects.
# Do not use level 1: it accepted wrong passwords with gss-ntlmssp 1.2.0.
RUN echo 'export NTLM_USER_FILE=/etc/apache2/ntlm-users.txt' >> /etc/apache2/envvars \
 && echo 'export LM_COMPAT_LEVEL=2' >> /etc/apache2/envvars \
 && echo "You're in!" > /var/www/html/index.html

CMD ["apachectl", "-D", "FOREGROUND"]
