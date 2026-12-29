-- Local draft. Review before applying. No Storage or prescription changes.
-- Each photo is a product example. Its form and strength never drive prescribing.
-- Excluded candidates: the bromhexine injection and the noncommercial historic Ponstan pack.
BEGIN;

CREATE TABLE IF NOT EXISTS public.medicine_photo_catalogue (
    medicine_name text PRIMARY KEY,
    photo_path text UNIQUE CHECK (photo_path ~ '^[a-z][a-z0-9_]{0,63}[.]jpg$'),
    credit text,
    licence text,
    licence_url text,
    source_url text,
    example_note text NOT NULL CHECK (btrim(example_note) <> ''),
    source_note text,
    CHECK (photo_path IS NULL OR (
        nullif(btrim(credit), '') IS NOT NULL
        AND nullif(btrim(licence), '') IS NOT NULL
        AND licence_url IS NOT NULL AND licence_url LIKE 'https://%'
        AND source_url IS NOT NULL AND source_url LIKE 'https://%'
    ))
);

ALTER TABLE public.medicine_photo_catalogue ENABLE ROW LEVEL SECURITY;

REVOKE ALL ON TABLE public.medicine_photo_catalogue FROM PUBLIC, anon, authenticated;
GRANT SELECT ON TABLE public.medicine_photo_catalogue TO anon, authenticated;

DROP POLICY IF EXISTS medicine_photo_catalogue_public_read ON public.medicine_photo_catalogue;
CREATE POLICY medicine_photo_catalogue_public_read
    ON public.medicine_photo_catalogue FOR SELECT TO anon, authenticated
    USING (true);

INSERT INTO public.medicine_photo_catalogue
    (medicine_name, photo_path, credit, licence, licence_url, source_url, example_note, source_note)
VALUES
    ('Paracetamol', 'paracetamol.jpg', 'Dineshkumar Nallaveerappan', 'CC BY-SA 4.0', 'https://creativecommons.org/licenses/by-sa/4.0/', 'https://commons.wikimedia.org/wiki/File:Paracetamol_650.jpg', 'Welset-650 650 mg tablets in a blister.', NULL),
    ('Ibuprofen', 'ibuprofen.jpg', 'Ragesoss', 'CC BY-SA 3.0', 'https://creativecommons.org/licenses/by-sa/3.0/', 'https://commons.wikimedia.org/wiki/File:200mg_ibuprofen_tablets.jpg', 'CareOne 200 mg tablets.', NULL),
    ('Mefenamic acid', 'mefenamic_acid.jpg', 'Tauralbus', 'CC BY 2.0', 'https://creativecommons.org/licenses/by/2.0/', 'https://www.flickr.com/photos/25507134@N00/33110115198/', 'Mefenam 500 mg film-coated tablets (packaging only).', NULL),
    ('Cetirizine', 'cetirizine.jpg', 'Danny S.', 'CC BY-SA 3.0', 'https://creativecommons.org/licenses/by-sa/3.0/', 'https://commons.wikimedia.org/wiki/File:Cetirizine_-_by_Danny_S.jpg', 'Tablets in a blister. Strength is unclear.', NULL),
    ('Chlorpheniramine', 'chlorpheniramine.jpg', 'Shartz2', 'CC BY-SA 3.0', 'https://creativecommons.org/licenses/by-sa/3.0/', 'https://commons.wikimedia.org/wiki/File:Clorfenamina.jpg', 'Syrup bottle. Strength is unclear.', NULL),
    ('Loratadine', 'loratadine.jpg', 'Malcolm Koo (Mk2010)', 'CC BY-SA 4.0', 'https://creativecommons.org/licenses/by-sa/4.0/', 'https://commons.wikimedia.org/wiki/File:Fortune_NT-Alergi_tablet_(contains_Loratadine_10mg).jpg', 'Fortune NT-Alergi 10 mg tablets.', 'The source permission text says CC BY 4.0. Its licence box says CC BY-SA 4.0. This demo uses CC BY-SA 4.0.'),
    ('Dextromethorphan', 'dextromethorphan.jpg', 'Togabi', 'CC BY-SA 4.0', 'https://creativecommons.org/licenses/by-sa/4.0/', 'https://commons.wikimedia.org/wiki/File:Dextromethorphan_Tablet-15.jpg', 'Medicon 15 mg tablets in a blister.', NULL),
    ('Bromhexine', 'bromhexine.jpg', 'Schekinov Alexey Victorovich', 'CC BY-SA 4.0', 'https://creativecommons.org/licenses/by-sa/4.0/', 'https://commons.wikimedia.org/w/index.php?curid=68867833', 'Bromhexine-UBF 8 mg oral tablets in a blister and box.', NULL),
    ('Omeprazole', 'omeprazole.jpg', 'W.carter', 'CC0 1.0', 'https://creativecommons.org/publicdomain/zero/1.0/', 'https://commons.wikimedia.org/wiki/File:Omeprazol_Activis_bottle.jpg', 'Omeprazol Activis 20 mg capsules and bottle.', NULL),
    ('Metoclopramide', 'metoclopramide.jpg', 'Zack Kostevc', 'Public domain (author release; Commons also lists CC0 1.0)', 'https://creativecommons.org/publicdomain/zero/1.0/', 'https://commons.wikimedia.org/wiki/File:Maxolon,_Metoclopramide_Hydrochloride_Anhydrous_10MG_Tablet,_Box,_Tablet_Sheet.jpg', 'Maxolon 10 mg tablets, blister and box.', NULL)
ON CONFLICT (medicine_name) DO NOTHING;

COMMIT;
