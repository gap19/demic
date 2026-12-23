# Demic

Offline, open-source Android reader designed for reading academic PDF articles and EPUB documents on compact screens up to seven inches.

## Overview

Scientific articles are commonly typeset in multi-column A4 or US Letter layouts intended for printed paper or wide desktop monitors. Reading these files on compact mobile screens ordinarily requires constant horizontal panning and repeated pinch zooming.

Demic runs a deterministic layout segmentation and typographic reflow engine entirely on the user's device, with zero network access and zero integration with remote services or artificial intelligence APIs.

### Main Capabilities

- Local layout analysis for single-column, two-column, and mixed-layout academic PDFs (adaptive XY-Cut zone segmentation), paired with automatic and user-selectable conversion profiles for **journal articles** versus **dissertations, theses, preprints, and long single-column manuscripts** (adaptive 1.5/double-spacing leading calibration, Table of Contents protection, indented academic blockquotes, and page-bottom footnote separation).
- Deterministic diacritic and glyph recovery for Portuguese, Spanish, and Latin typography (spatial fusion of TeX OT1 overstruck accents and cedillas, Adobe Glyph List / WinAnsi fallback when `/ToUnicode` maps are missing, and collapsible space normalization).
- Kindle-style strictly offline trilingual dictionary (**Portuguese, English, and Spanish**) embedded locally in compact block-compressed `.demicdict` archives, featuring morphological lemmatization, enclitic pronoun stripping, and Portuguese translations for English and Spanish terms.
- Statistical removal of repetitive running headers, footers, page numbers, peer-review line numbers, and rotated lateral margin stamps.
- Visual extraction of article titles and authors from page typography, filtering out common word-processor template metadata artifacts.
- Bilingual dehyphenation (English and Brazilian Portuguese), preserving Portuguese enclitic pronouns and known compound terms across line breaks.
- Inline mathematical variables, superscripts, and subscripts in reflowed text, paired with high-resolution transparent-ink rendering for isolated display equations.
- Detection of embedded images and PDF vector graphics (such as charts and diagrams) with caption pairing, high-DPI cropping, and pinch-to-zoom inspection.
- Responsive academic table rendering with horizontal scrolling and one-tap access to the original 300 DPI table snapshot.
- Interactive bibliographic citation previews supporting IEEE/ACM numeric brackets, SBC author-year brackets, APA/ABNT parenthetical citations, and native PDF internal links.
- Paper comfort engine with five calibrated surfaces (Paper Cream, Classic Sepia, Matte E-Ink, OLED Night, and Editorial White), adjustable warm amber filter, subtle monochrome paper grain texture, reader-scoped brightness control, and figure blending.
- Paginated reading flow (tap zones, horizontal swipe, physical volume buttons, and pinch-to-scale font size) alongside continuous scroll mode.
- Synchronized Original PDF Mirror: one tap switches to the exact corresponding original PDF page with the active paper filter applied.
- Scanned PDFs without a text layer are detected automatically and opened in the original layout with zoom and the active paper filter.
- Local library, highlights anchored to exact character offsets, study notes, document-wide search across every section, and Markdown notes export.
- Opening documents directly from file managers and the Android share sheet, with cancellable local processing.
- Bilingual interface: automatically adopts Brazilian Portuguese when the Android device is configured for `pt-BR`, and English for all other device locales, with a manual override in Settings.
- Companion offline JVM command-line tool (`:cli-jvm`) sharing the same `:core-reflow` engine for local layout inspection and batch conversion to open `.demic.epub` packages.

## Strictly Offline Architecture

Demic declares no network permissions. Both `android.permission.INTERNET` and `android.permission.ACCESS_NETWORK_STATE` are explicitly stripped from the merged Android manifest via `tools:node="remove"`. The local typographic rendering canvas disables network loading and serves local assets exclusively through `WebViewAssetLoader`. See [PRIVACY.md](PRIVACY.md) for verification instructions using `aapt2`.

## Repository Structure

- `:core-reflow`: Pure Kotlin deterministic PDF layout analysis, citation linker, and EPUB 3 / `.demic.epub` package engine.
- `:app`: Native Android application built with Kotlin, Jetpack Compose, Room, PDFBox-Android (Apache-2.0), native Android `PdfRenderer`, and SIL OFL-1.1 typefaces (Literata, Source Serif 4, Inter, and Atkinson Hyperlegible).
- `:cli-jvm`: Offline desktop JVM command-line tool using Apache PDFBox (Apache-2.0) for batch conversion and local regression auditing.

## Building from Source

Requirements: JDK 21 and Android SDK (API 35, Build Tools 35.0.0).

```bash
./gradlew :core-reflow:test :cli-jvm:test :app:testDebugUnitTest
./gradlew :app:assembleDebug
```

The reader script (`reader.js`) is covered by an instrumented test that requires a connected device or emulator:

```bash
./gradlew :app:connectedDebugAndroidTest
```

Release builds are shrunk with R8. Signing reads `demic.storeFile` (optional, defaulting to `.tooling/release.keystore`), `demic.storePassword`, `demic.keyAlias`, and `demic.keyPassword` from the untracked `local.properties` file, or the environment variables `DEMIC_STORE_FILE`, `DEMIC_STORE_PASSWORD`, `DEMIC_KEY_ALIAS`, and `DEMIC_KEY_PASSWORD`. Without these values, `assembleRelease` produces an unsigned APK.

```bash
./gradlew :app:assembleRelease
```

To use the offline JVM command-line converter:

```bash
./gradlew :cli-jvm:run --args="convert /path/to/paper.pdf --out /path/to/paper.demic.epub"
```

## Disclaimer of Warranty and Limitation of Liability

This software is shared publicly and free of charge under the MIT License, strictly "as is", solely with the intention of being useful to third parties, without warranties or representations of any kind, whether express or implied, including merchantability, fitness for a particular purpose, typographic accuracy, or non-infringement. The author is completely exempt from any responsibility or liability whatsoever for direct, indirect, incidental, academic, technical, or legal damages or losses arising from the use or inability to use this software, including extraction or reflow inaccuracies, omitted mathematical symbols or bibliographic references, or loss of locally stored data. Demic operates exclusively offline without network permissions and does not supply, host, or transmit documents. Each user bears sole legal and ethical responsibility for the acquisition, possession, copyright compliance, and authorized use of all files opened locally on their device.

---

## Versão em Português (Brasil)

O Demic é um leitor acadêmico de código aberto para Android, integralmente offline, concebido para a leitura confortável de artigos científicos em PDF e documentos EPUB em telas móveis compactas de até sete polegadas.

### Principais Recursos

- Análise geométrica local para PDFs acadêmicos de uma coluna, duas colunas e leiautes mistos por segmentação adaptativa XY-Cut, combinada a perfis automáticos e selecionáveis para **artigos científicos** e para **dissertações, teses, preprints e textos longos** (calibração adaptativa de entrelinha 1,5 e dupla, proteção de sumários com linhas pontilhadas, citações diretas longas em bloco e separação de notas de rodapé).
- Recuperação determinística de acentuação, cedilha, til e ligaduras em português e espanhol (recomposição espacial de acentos sobrepostos TeX OT1, decodificação alternativa via Adobe Glyph List / WinAnsi em fontes sem tabela `/ToUnicode` e normalização de espaços inquebráveis).
- Dicionário trilíngue integralmente offline (**português, inglês e espanhol**) ao estilo Kindle, embarcado localmente em arquivos compactados `.demicdict`, com lematização morfológica, tratamento de ênclises pronominais e tradução para o português ao consultar termos em inglês ou espanhol.
- Remoção estatística de cabeçalhos e rodapés repetitivos, numeração isolada de páginas, números de linha de revisão por pares e carimbos verticais de margem.
- Extração visual do título e da autoria diretamente da tipografia da primeira página, descartando metadados residuais de modelos de edição.
- Desifenização bilíngue (português brasileiro e inglês), com preservação de próclises e ênclises pronominais em português e de compostos hifenizados conhecidos.
- Preservação de variáveis matemáticas inline, sobrescritos e subscritos no texto refluído, combinada à renderização em alta definição com tinta transparente para equações isoladas em bloco.
- Detecção de imagens embutidas e gráficos vetoriais do PDF com pareamento de legendas, recorte em alta resolução e ampliação por pinça.
- Reconstrução de tabelas acadêmicas com rolagem horizontal e acesso imediato ao recorte original em 300 DPI.
- Consulta rápida de referências bibliográficas em painel inferior para citações numéricas (IEEE/ACM), autor-ano entre colchetes (padrão SBC), autor-ano entre parênteses (APA/ABNT) e vínculos internos nativos do PDF.
- Motor de conforto visual em cinco perfis de papel (Creme Papel, Sépia Clássico, Tinta Eletrônica Fosca, Noturno OLED e Branco Editorial), filtro contínuo de luz âmbar, textura sutil de fibra de papel, controle próprio de brilho e harmonização cromática de figuras.
- Modo paginado (toque nas bordas, deslize horizontal, teclas físicas de volume e gesto de pinça para ajuste de fonte) e modo de rolagem contínua.
- Espelho sincronizado do PDF original: um toque exibe a página exata do documento original mantendo o filtro de papel ativo.
- Detecção automática de PDFs digitalizados sem camada de texto, exibidos no leiaute original com ampliação e filtro de papel ativo.
- Biblioteca local offline, destaques ancorados em posições exatas do texto, notas de estudo, busca em todas as seções do documento e exportação do fichamento em Markdown.
- Abertura de documentos diretamente pelo gerenciador de arquivos e pelo menu de compartilhamento do Android, com processamento local passível de cancelamento.
- Interface integralmente bilíngue: segue automaticamente o idioma português brasileiro quando o sistema Android estiver configurado em `pt-BR` e o inglês em todos os demais casos, com seleção manual disponível exclusivamente no menu de Configurações.

### Isenção de Garantia e Limitação Integral de Responsabilidade

Este software é compartilhado publicamente e de forma gratuita sob a Licença MIT, estritamente no estado em que se encontra ("as is"), exclusivamente com a intenção de ser útil a terceiros, sem garantias ou declarações de qualquer natureza, expressas ou implícitas, incluindo adequação a fins específicos, precisão editorial ou ausência de infrações. O autor fica integralmente isento de toda e qualquer responsabilidade civil, acadêmica, técnica ou jurídica por danos diretos, indiretos ou incidentais, perdas de dados, imprecisões de extração ou refluxo tipográfico, omissões de símbolos matemáticos ou citações bibliográficas. O Demic opera exclusivamente de modo offline, não declara permissões de rede e não fornece, hospeda nem transmite arquivos. Cabe exclusivamente a cada pessoa usuária a responsabilidade legal e ética pela obtenção, posse, conformidade autoral e uso legítimo dos documentos abertos localmente em seu dispositivo.

Este repositório público destina-se exclusivamente ao desenvolvimento pessoal e ao compartilhamento livre no estado em que se encontra, não sendo aceitas contribuições externas nem solicitações de alteração.

## License

Released under the [MIT License](LICENSE). Third-party open-source component notices are documented in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md). This public repository is maintained exclusively for personal development and public sharing as is; external contributions and pull requests are not accepted.
