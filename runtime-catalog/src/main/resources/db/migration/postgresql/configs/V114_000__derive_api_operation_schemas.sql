ALTER TABLE models ADD COLUMN is_api boolean NOT NULL DEFAULT false;

ALTER TABLE specification_source ADD COLUMN file_path text;

COMMENT ON COLUMN operations.request_schema IS 'Deprecated. Used by historical specifications. APIs derive request schemas from source files.';
COMMENT ON COLUMN operations.response_schemas IS 'Deprecated. Used by historical specifications. APIs derive response schemas from source files.';
