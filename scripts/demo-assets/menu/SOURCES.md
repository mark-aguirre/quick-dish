# Demo menu photos - sources and licences

The sixteen PNGs in this folder are the product images `scripts/seed-demo-data.ps1` uploads for the `demo`
tenant, one per product. Every one is a real food photograph from [Pexels](https://www.pexels.com), used under
the [Pexels License](https://www.pexels.com/license/), which allows free use for commercial and non-commercial
purposes and does not require attribution. The credits below are given anyway, because crediting the
photographer is the right thing to do and it records where each file came from.

No image here comes from a web image search, a stock library that charges, or any source whose licence is
unclear. Nothing in this folder is a QuickDish trademark or a real restaurant's menu.

## How the files were produced

Each photo was downloaded from the Pexels image CDN as a square centre crop
(`?auto=compress&cs=tinysrgb&fit=crop&w=1200&h=1200`), scaled to 512x512 with Lanczos resampling and re-encoded
as a 256-colour PNG, after which every metadata chunk the encoder had carried over (`eXIf`) was stripped. Each
file therefore holds only `IHDR`, `pHYs`, `PLTE`, `tRNS`, `IDAT` and `IEND` - no EXIF, XMP or ICC payload for
the API's image inspector to scan - and weighs around 150 KB, far below the 5 MiB upload limit, the 12,000 px
side limit and the per-tenant storage quota.

## Credits

| File | Product | Photo page | Photographer | Licence |
| --- | --- | --- | --- | --- |
| `chicken-adobo.png` | Chicken Adobo | https://www.pexels.com/photo/a-spicy-chicken-topped-with-sesame-seeds-paired-with-rice-6368743/ | Pexels contributor (name on the photo page) | Pexels License |
| `beef-tapa.png` | Beef Tapa | https://www.pexels.com/photo/filipino-breakfast-with-eggs-and-corned-beef-37478618/ | Pexels contributor (name on the photo page) | Pexels License |
| `pork-sisig.png` | Pork Sisig | https://www.pexels.com/photo/cooked-meat-and-vegetables-on-a-cast-iron-pan-5338134/ | Pexels contributor (name on the photo page) | Pexels License |
| `crispy-pata.png` | Crispy Pata | https://www.pexels.com/photo/roasted-meat-with-vegetables-and-sauce-19362406/ | Pexels contributor (name on the photo page) | Pexels License |
| `pancit-canton.png` | Pancit Canton | https://www.pexels.com/photo/person-getting-noodles-using-chopsticks-5848504/ | Pexels contributor (name on the photo page) | Pexels License |
| `pancit-bihon.png` | Pancit Bihon | https://www.pexels.com/photo/noodles-and-chopsticks-4223929/ | Pexels contributor (name on the photo page) | Pexels License |
| `pancit-palabok.png` | Pancit Palabok | https://www.pexels.com/photo/eating-noodles-with-shrimps-and-bamboo-shoots-using-chopsticks-19252760/ | Pexels contributor (name on the photo page) | Pexels License |
| `lomi.png` | Lomi | https://www.pexels.com/photo/delicious-filipino-la-paz-batchoy-with-toppings-36910612/ | Pexels contributor (name on the photo page) | Pexels License |
| `lumpiang-shanghai.png` | Lumpiang Shanghai | https://www.pexels.com/photo/crispy-filipino-lumpia-with-dipping-sauce-33712073/ | Pexels contributor (name on the photo page) | Pexels License |
| `garlic-rice.png` | Garlic Rice | https://www.pexels.com/photo/fried-egg-on-fried-rice-with-cucumber-slices-9980875/ | Pexels contributor (name on the photo page) | Pexels License |
| `steamed-rice.png` | Steamed Rice | https://www.pexels.com/photo/39983836/ | Pexels contributor (name on the photo page) | Pexels License |
| `chicharon.png` | Chicharon | https://www.pexels.com/photo/34147124/ | Matheus Andrade (https://www.pexels.com/@andrademattheus/) | Pexels License |
| `calamansi-juice.png` | Calamansi Juice | https://www.pexels.com/photo/drink-with-fruit-6577231/ | Nidhin K S | Pexels License |
| `iced-tea.png` | Iced Tea | https://www.pexels.com/photo/drink-with-ice-cube-in-a-glass-10610311/ | Pexels contributor (name on the photo page) | Pexels License |
| `buko-juice.png` | Buko Juice | https://www.pexels.com/photo/20720084/ | Pexels contributor (name on the photo page) | Pexels License |
| `sagot-gulaman.png` | Sago't Gulaman | https://www.pexels.com/photo/chilled-thai-iced-tea-with-tapioca-pearls-33241809/ | Pexels contributor (name on the photo page) | Pexels License |

Where a photographer is listed as "Pexels contributor", the name was not recorded when the file was added:
Pexels serves its photo pages only to browsers and its API needs a key, so the name could not be read from here.
Open the photo page in a browser to see it. The Pexels License does not require the credit, so no file in this
folder is used outside its licence.

Each file's bytes come from `https://images.pexels.com/photos/<id>/pexels-photo-<id>.jpeg`, where `<id>` is the
number at the end of the photo page URL above.

## Replacing a photo

Keep the file name: `$script:DemoProducts` in `scripts/seed-demo-data.ps1` maps each product to its file by
name. Save a square PNG or JPEG under 5 MiB, re-encoded so no metadata survives, add a row above, and re-run the
seed with `-ReplaceImages` to push it to a tenant that already has images.
