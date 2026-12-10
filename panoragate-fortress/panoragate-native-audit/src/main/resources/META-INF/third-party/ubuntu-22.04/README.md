# Linux x86_64 audit runtime compatibility dependencies

The following shared libraries are from the amd64 binary packages installed on the Ubuntu 22.04 build host. They replace the bundled variants that required glibc 2.38. The audit bundle was verified on glibc 2.35; the FFmpeg build itself also requires glibc 2.35.

| File | Ubuntu binary package | Package version | Source package |
| --- | --- | --- | --- |
| libstdc++.so.6 | libstdc++6 | 12.3.0-1ubuntu1~22.04.3 | gcc-12 |
| libcap.so.2 | libcap2 | 1:2.44-1ubuntu0.22.04.3 | libcap2 |
| libudev.so.1 | libudev1 | 249.11-0ubuntu3.23 | systemd |

The original package copyright and licensing notices accompany these components.
