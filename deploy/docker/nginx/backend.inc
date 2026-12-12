# Never derive upstream addresses or trusted client identity from incoming headers.
rewrite ^/prod-api/(.*)$ /$1 break;
proxy_pass $panoragate_backend;
proxy_http_version 1.1;
proxy_set_header Host $http_host;
proxy_set_header X-Real-IP $remote_addr;
proxy_set_header X-Forwarded-For $remote_addr;
proxy_set_header X-Forwarded-Proto $scheme;
