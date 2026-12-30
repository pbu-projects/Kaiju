CREATE INDEX IF NOT EXISTS idx_admin_regions_country_level
    ON administrative_regions (LOWER(country_code), level);
