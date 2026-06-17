# Vernacular PDF Runtime

## Overview

This module is Playwright-only. It is intended for production vernacular PDFs where Hindi, Indic scripts, Arabic, mixed scripts, and browser-grade typography are required.

Layering:

- `VernacularRichTextPdfUtils` prepares and sanitizes rich-text HTML.
- `VernacularPdfUtils` is the public rendering API and delegates rendering to Playwright.
- `PlaywrightPdfRenderer` and `PlaywrightWorkerPool` own Chromium lifecycle, queueing, timeouts, metrics, and graceful restart.
- `PdfPostProcessor` owns existing PDF stamping/watermark operations.

Do not add alternate Java HTML rendering back into this module. If the host application needs a legacy English renderer, keep it as a separate module/class outside the vernacular generator.

## Configuration Model

Runtime configuration is supplied by the host application through `PdfGeneratorConfig.configure(PdfGeneratorConfigSnapshot)`. The library no longer reads PDF settings from system properties, except normal JVM/application environment concerns such as `user.dir`.

Current snapshot:

```java
public record PdfGeneratorConfigSnapshot(
    int poolSize,
    long renderTimeoutMs,
    long startupTimeoutMs,
    long acquireTimeoutMs,
    long drainTimeoutMs,
    int maxConsecutiveFailures,
    Boolean playWrightEnabled,
    boolean disableSandbox
) {}
```

Default values:

| Field | Default | Meaning |
| --- | ---: | --- |
| `poolSize` | `4` | Number of Playwright workers and maximum concurrent renders. |
| `renderTimeoutMs` | `30000` | Max time allowed for one render task. |
| `startupTimeoutMs` | `30000` | Max time to wait for Chromium workers to start. |
| `acquireTimeoutMs` | `10000` | Max time caller waits to enqueue a render when the queue is full. |
| `drainTimeoutMs` | `40000` | Max graceful-drain time for detached Playwright pools. Must be `>= renderTimeoutMs`. |
| `maxConsecutiveFailures` | `5` | Consecutive failures before circuit-breaker protection blocks new renders. |
| `playWrightEnabled` | `true` | Global Playwright renderer kill switch. When `false`, render calls fail fast before entering the worker pool. |
| `disableSandbox` | `false` | Disables Chromium sandbox only when the container runtime requires it. |

Example DB/key-value JSON:

```json
{
  "poolSize": 4,
  "renderTimeoutMs": 30000,
  "startupTimeoutMs": 120000,
  "acquireTimeoutMs": 15000,
  "drainTimeoutMs": 40000,
  "maxConsecutiveFailures": 5,
  "playWrightEnabled": true,
  "disableSandbox": false
}
```

## Spring Integration

Load the snapshot during app startup and call `PdfGeneratorConfig.configure(snapshot)`. Avoid naming the Spring bean `PdfGeneratorConfig` because it conflicts with the library class name.

```java
package com.ofcredit.oxyzo.core.loan.richTextPdf.config;

import com.ofb.libs.utils.pdfGenerator.PdfGeneratorConfigSnapshot;
import com.ofcredit.oxyzo.core.kv.service.KeyValueService;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component
public class PdfGeneratorConfigLoader {

    private static final String PDF_GENERATOR_CONFIG = "PDF_GENERATOR_CONFIG";

    @Autowired
    private KeyValueService keyValueService;

    @PostConstruct
    public void configureOnStartup() {
        configure();
    }

    public void configure() {
        PdfGeneratorConfigSnapshot snapshot =
            keyValueService.get(PDF_GENERATOR_CONFIG, PdfGeneratorConfigSnapshot.class);
        if (snapshot != null) {
            com.ofb.libs.utils.pdfGenerator.PdfGeneratorConfig.configure(snapshot);
        }
    }

    public void reConfigureManually() {
        configure();
    }
}
```

Use `javax.annotation.PostConstruct` instead of `jakarta.annotation.PostConstruct` if the host project is still on older Spring/Jakarta dependencies.

Expose an internal admin API only if runtime DB reconfiguration is needed. That API should update the key-value JSON and then call `reConfigureManually()`.

## Playwright Worker Pool

Each Playwright worker owns:

- One Java worker thread.
- One `Playwright` instance.
- One Chromium `Browser` process.
- One render task at a time.

Each render task creates a fresh `BrowserContext` and `Page`, then closes them after the PDF is generated. This keeps cookies, headers, storage, and page state isolated per PDF.

Maximum active pages equals `poolSize`. If `poolSize=4`, four PDFs can render concurrently. Additional requests enter a bounded `BlockingQueue` with capacity `poolSize * 4`.

If the queue is full, the caller waits up to `acquireTimeoutMs`. If no slot is available within that time, the render fails fast instead of allowing unbounded memory growth.

## Runtime Reconfiguration

`PdfGeneratorConfig.configure(snapshot)` restarts the Playwright pool when pool-affecting values change:

- `poolSize`
- `startupTimeoutMs`
- `disableSandbox`

The active pool is detached and drained. In-flight PDF generations are allowed to complete; the next render creates a fresh pool with the new values.

## Timeouts

`renderTimeoutMs` is the per-task render deadline. Set it above the expected p95/p99 PDF render time.

`acquireTimeoutMs` is queue wait time, not page rendering time. With average render time around 3 seconds and `poolSize=4`, `15000ms` is a reasonable starting point because it allows several batches to clear before rejecting excess load.

`startupTimeoutMs` is the time allowed for Playwright workers and Chromium to become ready.

`drainTimeoutMs` is the bounded graceful-drain timeout. When a pool is detached for pool-affecting config change:

- Running tasks are allowed to finish.
- Queued tasks are allowed to drain while workers are still alive.
- After `drainTimeoutMs`, remaining queued tasks are failed and workers are force-stopped.
- If a task is stuck until its render timeout, resources close after the timeout path completes.

Set `drainTimeoutMs >= renderTimeoutMs`. A practical default is `renderTimeoutMs + 10000`.

## Circuit Breaker

If Playwright has `maxConsecutiveFailures` failures one after another, circuit-breaker protection opens and new render calls fail immediately before queueing. A successful render resets the consecutive failure count to zero.

Operationally, if the breaker opens because Chromium is unhealthy, reconfigure or restart the pool/application after fixing the cause. Do not expect normal traffic to self-heal if all new renders are being rejected.

## URL Rendering

Raw HTML rendering is locked down: JavaScript is disabled and external network requests are blocked except `data:` URIs.

URL rendering uses Playwright browser navigation, request headers, and wait time:

- `VernacularPdfUtils.createPdfFileFromUrl(...)`
- `VernacularPdfUtils.createPdfFileFromUrlWithLetterHead(...)`
- `VernacularPdfUtils.createPdfBytesFromUrl(...)`
- `VernacularPdfUtils.createPdfBytesFromUrlWithLetterHead(...)`
- `VernacularPdfUtils.generateUsingPlaywrightFromUrl(...)`
- `VernacularPdfUtils.generateUsingPlaywrightFromUrlBytes(...)`

URL rendering supports extra headers and `timeoutToWaitMs`. The page navigates, waits for network idle, then waits the requested time before PDF generation. The effective render timeout is at least `timeoutToWaitMs + 5000`.

## Fonts And Language Hints

Noto fonts are packaged under `src/main/resources/fonts`. The renderer does not depend on host fonts, so output is reproducible across environments.

Playwright embeds script-specific font faces through `VernacularPdfUtils.FontSource`. Fonts are base64 embedded into the generated HTML/CSS and Chromium subsets fonts in the final PDF.

`VernacularPdfUtils.annotateLanguageHints` adds language/script hints that let CSS selectors such as `[lang='hi-IN']` choose the correct font. Do not remove it unless all script-specific styling is replaced with another deterministic mechanism.

## Letterhead Layout Contract

Letterhead spacing is controlled centrally through `RenderOptions`.

Measured letterhead:

- Header: `35mm`, approximately `132px`.
- Footer: `45mm`, approximately `170px`.

Default body safe area:

- Top: `50mm`, approximately `189px`.
- Bottom: `50mm`, approximately `189px`.

Rules:

- Keep top body margin greater than header template height.
- Keep bottom body margin greater than footer template height.
- Do not hard-code independent header/footer dimensions in renderer code or tests.
- Playwright renders the letterhead through Chromium header/footer templates.

## Runtime Dependencies

Required:

- Java 17 or newer.
- Playwright Java dependency.
- Playwright Chromium installed in the runtime image.
- Chromium OS packages installed at image/build time.
- Packaged Noto fonts in application resources.

Install Chromium during image creation, not during request handling:

```sh
mvn exec:java -e -Dexec.mainClass=com.microsoft.playwright.CLI \
  -Dexec.args="install --with-deps chromium"
```

If OS dependencies are already installed:

```sh
mvn exec:java -e -Dexec.mainClass=com.microsoft.playwright.CLI \
  -Dexec.args="install chromium"
```

Set `PLAYWRIGHT_BROWSERS_PATH` consistently during image build and application startup if a shared browser directory is used. Re-run browser installation whenever the Playwright dependency version is upgraded.

Keep Chromium sandboxing enabled by default. Set `disableSandbox=true` only when the container runtime cannot support the sandbox and the security tradeoff is accepted.

## Capacity And Monitoring

Monitor both JVM and OS/container memory. Chromium memory is mostly outside Java heap, so JVM heap alone is not enough.

Track:

- JVM heap and GC.
- Process/container RSS.
- Chromium process count and RSS.
- Playwright queue wait failures.
- Render latency p50/p95/p99.
- Consecutive failures and circuit-breaker opens.
- Pool rebuild/drain events.
- Generated PDF size.

Chromium may emit shaped Indic glyphs as PDF drawing instructions. Vernacular PDFs can be larger than simple Java PDF output even when fonts are subset correctly. Capacity-test storage, network bandwidth, and render latency with representative production documents.

## Validation

Compile and run the sample:

```sh
mvn clean compile
mvn exec:java -Dexec.mainClass=org.example.Main
```

Load test example:

```sh
mvn org.codehaus.mojo:exec-maven-plugin:3.6.3:java \
  -Dexec.mainClass=org.example.Main \
  -Dexec.args="--load-test 1000 load-test-output test.html 4"
```

Recommended checks before rollout:

- Golden-page visual checks for representative Hindi, mixed-script, table-heavy, and long-page documents.
- Pages near top, middle, and end of long PDFs, especially around letterhead/footer boundaries.
- Pool-size reconfiguration while renders are in flight.
- Render timeout, acquire timeout, Chromium startup failure, circuit-breaker behavior, and graceful drain.
- URL rendering with required headers and wait time.
- Spring startup config loading and manual reconfigure API.
- Production container smoke render after Chromium installation.

## Jsoup Upgrade Note

Newer Jsoup uses `org.jsoup.safety.Safelist`. Older `org.jsoup.safety.Whitelist` usages in the host project should be migrated by renaming `Whitelist` to `Safelist`.

Example:

```java
import org.jsoup.safety.Safelist;

Safelist safelist = Safelist.relaxed();
```

Do not downgrade Jsoup or add a fake compatibility `Whitelist` class. `Safelist` is the supported replacement.
