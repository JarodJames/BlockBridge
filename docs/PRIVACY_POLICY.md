# Block Bridge privacy policy

The policy is kept in one place, as the web page to publish:
[website-privacy/index.html](../website-privacy/index.html).

Update that page, including its effective date, whenever the developer details change or the app changes
what it stores, logs, sends or asks permission for.

## Put it online

The site is the [`website-privacy/`](../website-privacy/) folder, served by IIS at
`https://blockbridgeprivacy.fa-fo.co.za/`. Copy everything inside it, including `web.config`, over the
files in the site's folder on the server. `web.config` makes IIS show `404.html` for missing pages instead
of its own detailed error, which reveals folder paths on the server.

To check it, open these in a browser:

- `https://blockbridgeprivacy.fa-fo.co.za/` shows the policy, with the app icon in the browser tab.
- `https://blockbridgeprivacy.fa-fo.co.za/nothing-here` shows "This page doesn't exist".
