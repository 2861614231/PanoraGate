# Only the web container's own health probe uses cleartext in this mode.
listen 127.0.0.1:80;
listen 443 ssl;
ssl_certificate /run/panoragate-tls/fullchain.pem;
ssl_certificate_key /run/panoragate-tls/privkey.pem;
ssl_protocols TLSv1.2 TLSv1.3;
ssl_session_cache shared:platform_tls:10m;
ssl_session_tickets off;
