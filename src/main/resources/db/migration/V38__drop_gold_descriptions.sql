-- Gold listings no longer have a description; clear the ones saved earlier through the API.
UPDATE listings SET description = NULL WHERE listing_kind = 'GOLD' AND description IS NOT NULL;
