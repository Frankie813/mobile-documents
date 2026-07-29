## studylink/mobile-documents

Native document viewer and picker for NativePHP Mobile. Two bridge functions:
`Documents.Open` (OS preview of a local file) and `Documents.Pick` (OS document
picker; result arrives as a native event, never a return value).

### Opening a file

<code-snippet name="Open a local file in the OS preview" lang="php">
use StudyLink\Documents\Facades\Documents;

Documents::open($absolutePath);          // mime inferred from extension
Documents::open($absolutePath, 'application/pdf');
</code-snippet>

### Picking a document

The picked file is copied into the given directory (default
`storage_path('app/documents')`) and its absolute path arrives in the
`StudyLink\Documents\Events\DocumentPicked` event — payload shape mirrors
Camera's `MediaSelected`: `(bool $success, array $files, int $count, ?string $error, bool $cancelled)`.

<code-snippet name="Pick a document and catch the result in Livewire" lang="php">
Documents::pick(['pdf', 'jpg', 'png']);

#[On('native:StudyLink\Documents\Events\DocumentPicked')]
public function documentPicked(bool $success, array $files = [], int $count = 0, ?string $error = null, bool $cancelled = false): void
{
    // $files[0] = ['path' => ..., 'name' => ..., 'mime' => ...]
}
</code-snippet>

Both calls guard on `function_exists('nativephp_call')`, which is NOT an on-device
test (the Jump polyfill autoloads on dev machines) — reach this facade only through
bindings gated on `nativephp-internal.running`, or fake `PageCapture` in tests.
Never hand a `content://` URI or webview URL to `open()` — it takes a local
filesystem path.
