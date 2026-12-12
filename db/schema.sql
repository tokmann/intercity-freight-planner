-- PostgreSQL 17. Скрипт выполняется на пустой базе.
BEGIN;
CREATE EXTENSION IF NOT EXISTS btree_gist;

CREATE TABLE client (
    client_id integer PRIMARY KEY CHECK (client_id > 0),
    name varchar(200) NOT NULL CHECK (btrim(name) <> ''),
    inn varchar(12) NOT NULL UNIQUE CHECK (inn ~ '^([0-9]{10}|[0-9]{12})$'),
    contact_person varchar(160) NOT NULL,
    phone varchar(30) NOT NULL,
    email varchar(254) NOT NULL
);
CREATE TABLE body_type (
    body_type_id integer PRIMARY KEY CHECK (body_type_id > 0),
    name varchar(60) NOT NULL UNIQUE
);
CREATE TABLE permit (
    permit_id integer PRIMARY KEY CHECK (permit_id > 0),
    code varchar(20) NOT NULL UNIQUE,
    name varchar(160) NOT NULL
);
CREATE TABLE vehicle (
    vehicle_id integer PRIMARY KEY CHECK (vehicle_id > 0),
    body_type_id integer NOT NULL REFERENCES body_type ON DELETE RESTRICT,
    required_permit_id integer NOT NULL REFERENCES permit ON DELETE RESTRICT,
    plate varchar(20) NOT NULL UNIQUE,
    model varchar(160) NOT NULL,
    capacity_t numeric(12,3) NOT NULL CHECK (capacity_t > 0 AND capacity_t < 1000000000),
    volume_m3 numeric(12,3) NOT NULL CHECK (volume_m3 > 0 AND volume_m3 < 1000000000),
    tech_state varchar(20) NOT NULL CHECK (tech_state IN ('исправен', 'неисправен'))
);
CREATE TABLE driver (
    driver_id integer PRIMARY KEY CHECK (driver_id > 0),
    last_name varchar(60) NOT NULL,
    first_name varchar(60) NOT NULL,
    middle_name varchar(60),
    phone varchar(30) NOT NULL,
    license_number varchar(30) NOT NULL UNIQUE
);
CREATE TABLE driver_permit (
    driver_id integer NOT NULL REFERENCES driver ON DELETE RESTRICT,
    permit_id integer NOT NULL REFERENCES permit ON DELETE RESTRICT,
    valid_until date NOT NULL,
    PRIMARY KEY (driver_id, permit_id)
);
CREATE TABLE tariff (
    tariff_id integer PRIMARY KEY CHECK (tariff_id > 0),
    body_type_id integer NOT NULL REFERENCES body_type ON DELETE RESTRICT,
    dist_from_km numeric(12,3) NOT NULL CHECK (dist_from_km >= 0 AND dist_from_km < 1000000000),
    dist_to_km numeric(12,3) NOT NULL CHECK (dist_to_km > dist_from_km AND dist_to_km < 1000000000),
    rate_per_km numeric(10,2) NOT NULL CHECK (rate_per_km > 0 AND rate_per_km < 100000000),
    min_cost numeric(12,2) NOT NULL CHECK (min_cost >= 0 AND min_cost < 10000000000),
    danger_surcharge_pct numeric(5,2) NOT NULL CHECK (danger_surcharge_pct BETWEEN 0 AND 100),
    CONSTRAINT tariff_no_overlap EXCLUDE USING gist
        (body_type_id WITH =, numrange(dist_from_km, dist_to_km, '[)') WITH &&)
);
CREATE TABLE request (
    request_id integer PRIMARY KEY CHECK (request_id > 0),
    client_id integer REFERENCES client ON DELETE RESTRICT,
    body_type_id integer REFERENCES body_type ON DELETE RESTRICT,
    received_at timestamp(6) without time zone,
    loading_address varchar(300),
    unloading_address varchar(300),
    loading_time timestamp(6) without time zone,
    delivery_deadline timestamp(6) without time zone,
    cargo_mass_t numeric(12,3) CHECK (cargo_mass_t > 0 AND cargo_mass_t < 1000000000),
    cargo_volume_m3 numeric(12,3) CHECK (cargo_volume_m3 > 0 AND cargo_volume_m3 < 1000000000),
    places integer CHECK (places > 0),
    packaging varchar(80),
    dangerous boolean NOT NULL DEFAULT false,
    temperature_mode varchar(80),
    distance_km numeric(12,3) CHECK (distance_km > 0 AND distance_km < 1000000000),
    status varchar(30) NOT NULL CHECK (status IN
        ('зарегистрирована', 'ожидает сведений', 'отклонена', 'на согласовании', 'рейс запланирован')),
    CONSTRAINT request_dates CHECK (delivery_deadline > loading_time),
    CONSTRAINT request_complete CHECK (status = 'ожидает сведений' OR (
        client_id IS NOT NULL AND body_type_id IS NOT NULL AND received_at IS NOT NULL
        AND loading_address IS NOT NULL AND btrim(loading_address) <> ''
        AND unloading_address IS NOT NULL AND btrim(unloading_address) <> ''
        AND loading_time IS NOT NULL AND delivery_deadline IS NOT NULL
        AND cargo_mass_t IS NOT NULL AND cargo_volume_m3 IS NOT NULL AND places IS NOT NULL
        AND packaging IS NOT NULL AND btrim(packaging) <> '' AND distance_km IS NOT NULL))
);
CREATE TABLE trip (
    trip_id integer PRIMARY KEY CHECK (trip_id > 0),
    request_id integer NOT NULL REFERENCES request ON DELETE RESTRICT,
    vehicle_id integer NOT NULL REFERENCES vehicle ON DELETE RESTRICT,
    departure_time timestamp(6) without time zone NOT NULL,
    arrival_time timestamp(6) without time zone NOT NULL CHECK (arrival_time > departure_time),
    cost numeric(12,2) NOT NULL CHECK (cost >= 0 AND cost < 10000000000),
    status varchar(20) NOT NULL CHECK (status IN ('запланирован', 'выполняется', 'завершен')),
    CONSTRAINT trip_vehicle_no_overlap EXCLUDE USING gist
        (vehicle_id WITH =, tsrange(departure_time, arrival_time, '[)') WITH &&)
);
CREATE TABLE trip_driver (
    trip_id integer NOT NULL REFERENCES trip ON DELETE RESTRICT,
    driver_id integer NOT NULL REFERENCES driver ON DELETE RESTRICT,
    role varchar(20) NOT NULL CHECK (role IN ('основной', 'сменный')),
    PRIMARY KEY (trip_id, driver_id)
);

-- Индексы по внешним ключам, не покрытым левым префиксом PK или EXCLUDE.
CREATE INDEX vehicle_body_idx ON vehicle (body_type_id);
CREATE INDEX vehicle_permit_idx ON vehicle (required_permit_id);
CREATE INDEX driver_permit_permit_idx ON driver_permit (permit_id);
CREATE INDEX request_client_idx ON request (client_id);
CREATE INDEX request_body_idx ON request (body_type_id);
CREATE INDEX trip_request_idx ON trip (request_id);
CREATE INDEX trip_driver_driver_idx ON trip_driver (driver_id);
CREATE INDEX tariff_body_from_idx ON tariff (body_type_id, dist_from_km);
COMMIT;
