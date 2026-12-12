location / {
    try_files $uri $uri/ /index.html;
}

# Only authenticated SFTP and RDP binary streams need the larger limit.
location ~ ^/prod-api/fortress/(ssh/sessions/[^/]+/sftp/transfers/[^/]+|desktop/sessions/[^/]+/files)/(upload|download)$ {
    include /etc/nginx/panoragate/backend.inc;
    client_max_body_size 1g;
    proxy_request_buffering off;
    proxy_buffering off;
    client_body_timeout 125s;
    proxy_send_timeout 125s;
    proxy_read_timeout 125s;
}

location /prod-api/ {
    include /etc/nginx/panoragate/backend.inc;
    proxy_set_header Upgrade $http_upgrade;
    proxy_set_header Connection $connection_upgrade;
    # Keep large recording downloads from filling the bounded nginx tmpfs.
    proxy_max_temp_file_size 0;
    proxy_read_timeout 90s;
}
