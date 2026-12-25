#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."

sudo systemctl enable --now mariadb redis-server || true
sudo install -m 644 course/iot-design.service /etc/systemd/system/iot-design.service
python3 -m venv --system-site-packages .venv
.venv/bin/python -m pip install -r course/pi-requirements.txt || true

if [[ ! -e service.env ]]; then
    (umask 077; printf 'IOT_DESIGN_TOKEN=%s\n' "$(python3 -c 'import secrets; print(secrets.token_hex(24))')" > service.env)
fi
if ! grep -q '^IOT_MYSQL_DB=' service.env; then
    MYSQL_PW="$(python3 -c 'import secrets; print(secrets.token_hex(16))')"
    sudo mysql -e "CREATE DATABASE IF NOT EXISTS voicehome DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
                   CREATE USER IF NOT EXISTS 'voicehome'@'localhost' IDENTIFIED BY '${MYSQL_PW}';
                   CREATE USER IF NOT EXISTS 'voicehome'@'127.0.0.1' IDENTIFIED BY '${MYSQL_PW}';
                   GRANT ALL PRIVILEGES ON voicehome.* TO 'voicehome'@'localhost';
                   GRANT ALL PRIVILEGES ON voicehome.* TO 'voicehome'@'127.0.0.1';
                   FLUSH PRIVILEGES;"
    cat >> service.env <<EOF
IOT_MYSQL_HOST=127.0.0.1
IOT_MYSQL_PORT=3306
IOT_MYSQL_USER=voicehome
IOT_MYSQL_PASSWORD=${MYSQL_PW}
IOT_MYSQL_DB=voicehome
IOT_REDIS_HOST=127.0.0.1
IOT_REDIS_PORT=6379
IOT_REDIS_DB=0
EOF
    chmod 600 service.env
fi

sudo raspi-config nonint do_i2c 0
if [[ ! -c /dev/i2c-1 ]]; then
    sudo dtparam i2c_arm=on
    sudo modprobe i2c-dev
    for _ in {1..20}; do
        [[ -c /dev/i2c-1 ]] && break
        sleep 0.1
    done
fi
test -c /dev/i2c-1
sudo systemctl daemon-reload
sudo systemctl enable --now iot-design.service
