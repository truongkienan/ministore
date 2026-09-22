#!/bin/bash
set -euo pipefail

# Runs once, on first container start, when the data directory is empty.
# Creates one database and one owning role per PostgreSQL-owning service.

create_service_db() {
  local db="$1"
  local role="$2"
  local password="$3"

  echo "  creating $db owned by $role"

psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname postgres <<SQL
CREATE ROLE "$role" WITH LOGIN PASSWORD '$password';
CREATE DATABASE "$db" OWNER "$role";
REVOKE ALL ON DATABASE "$db" FROM PUBLIC;
GRANT CONNECT, TEMPORARY ON DATABASE "$db" TO "$role";
SQL
}

echo "Creating MiniStore service databases..."

create_service_db ministore_customer_auth     customer_auth_user     "$CUSTOMER_AUTH_DB_PASSWORD"
create_service_db ministore_internal_identity internal_identity_user "$INTERNAL_IDENTITY_DB_PASSWORD"
create_service_db ministore_customer          customer_user          "$CUSTOMER_DB_PASSWORD"
create_service_db ministore_address           address_user           "$ADDRESS_DB_PASSWORD"
create_service_db ministore_catalog           catalog_user           "$CATALOG_DB_PASSWORD"
create_service_db ministore_inventory         inventory_user         "$INVENTORY_DB_PASSWORD"
create_service_db ministore_cart              cart_user              "$CART_DB_PASSWORD"
create_service_db ministore_order             order_user             "$ORDER_DB_PASSWORD"
create_service_db ministore_payment           payment_user           "$PAYMENT_DB_PASSWORD"

echo "Done. 9 databases created."
