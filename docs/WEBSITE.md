# Website

The site is the [`website/`](../website/) folder: plain HTML and images, with nothing to build. It is
meant to live at `https://blockbridge.fa-fo.co.za/`, next to the privacy policy site.

## Put it online

1. **DNS (GoDaddy, domain `fa-fo.co.za`):** add an **A** record named `blockbridge` that points to the
   same address as `blockbridgeprivacy`.
2. **Web server (IIS):** copy everything inside `website/` to a new folder, then add a site for that
   folder with the host name `blockbridge.fa-fo.co.za`. Copy `web.config` too: it makes IIS serve the
   `.webp` images and the "page not found" page.
3. **nginx:** add `blockbridge.fa-fo.co.za` the same way as `blockbridgeprivacy.fa-fo.co.za`, and give it
   its own certificate. Redirect `http://` to `https://`.
4. **Check it:** open these in a browser that isn't on your own network.
   - `https://blockbridge.fa-fo.co.za/` shows the page, with its images and no certificate warning.
   - `https://blockbridge.fa-fo.co.za/sitemap.xml` shows the sitemap.
   - `https://blockbridge.fa-fo.co.za/nothing-here` shows "This page doesn't exist".

Any other static host works too. Only `web.config` is specific to IIS.

## Help people find it

Once the site is online:

- **Google Search Console:** add `https://blockbridge.fa-fo.co.za/`, submit `sitemap.xml`, and use
  *URL Inspection → Request indexing*. Bing Webmaster Tools can import the site from there.
- **Play Console:** Store settings → Website.
- **GitHub:** the repository's About box → Website.

## Change the colours

Every colour is in [`website/theme.css`](../website/theme.css), with a note saying where it shows. The
first block is for light mode and the second for dark mode. Upload `theme.css` again after changing it;
visitors see the new colours within about 10 minutes.

Three things don't follow `theme.css`, because they are pictures: the app screenshots, the app icon in
the browser tab, and `img/social.png`, which apps show when someone shares the link. The Google Play
badge must keep Google's own colours. The GitHub logo is white, so keep `--brand` and `--brand-dark` dark
enough for it to show. For light bands, use the black logo from the same pack.

## When something changes

- **The Google Play badge:** use only Google's artwork, unchanged, from the
  [Partner Marketing Hub](https://partnermarketinghub.withgoogle.com/brands/google-play/google-play/lockups-icons-badges/).
  Keep the trademark line in the footer.
- **The GitHub logo:** `img/github-logo-white.svg` is GitHub's own file, unchanged, from
  [brand.github.com](https://brand.github.com/foundations/logo).
- **A different address:** replace `https://blockbridge.fa-fo.co.za/` in `index.html`, `robots.txt` and
  `sitemap.xml`.
- **Xbox or Switch gets tested:** update the console table and the line under the buttons in
  `index.html`.
- **The page text:** update `lastmod` in `sitemap.xml`.
- **New app screenshots:** `img/app-light.webp` and `img/app-dark.webp` are `2-bridging.png` and
  `5-dark.png` from `play-store/screenshots/`, resized to 540 px wide. `step-add.webp` and
  `step-connect.webp` are crops of `3-add-server.png` and `1-home.png`, 810 × 750.
