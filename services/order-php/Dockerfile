# order-php: PHP 8.3 with Apache and the PostgreSQL driver.
FROM php:8.3-apache
RUN apt-get update \
    && apt-get install -y --no-install-recommends libpq-dev \
    && docker-php-ext-install pdo_pgsql \
    && apt-get purge -y --auto-remove \
    && rm -rf /var/lib/apt/lists/* \
    && a2enmod rewrite \
    && sed -i 's/^Listen .*/Listen 0.0.0.0:80/' /etc/apache2/ports.conf
COPY docker/apache-site.conf /etc/apache2/sites-available/000-default.conf
COPY docker/php.ini /usr/local/etc/php/conf.d/zz-shop.ini
COPY src /var/www/html/src
COPY public /var/www/html/public
EXPOSE 80
# Apache stops gracefully on SIGWINCH; the base image's exec-form CMD apache2-foreground is kept.
STOPSIGNAL SIGWINCH
