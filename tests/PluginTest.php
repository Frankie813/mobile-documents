<?php

$root = dirname(__DIR__);

it('has a valid manifest', function () use ($root) {
    $manifest = json_decode(file_get_contents($root.'/nativephp.json'), true);

    expect($manifest)->toBeArray()
        ->and($manifest['namespace'])->toBe('Documents')
        ->and($manifest['bridge_functions'])->toBeArray()->not->toBeEmpty();

    foreach ($manifest['bridge_functions'] as $function) {
        expect($function)->toHaveKey('name')
            ->and(isset($function['android']) || isset($function['ios']))->toBeTrue();
    }
});

it('declares the viewer and picker bridge functions', function () use ($root) {
    $manifest = json_decode(file_get_contents($root.'/nativephp.json'), true);
    $names = array_column($manifest['bridge_functions'], 'name');

    expect($names)->toContain('Documents.Open')
        ->and($names)->toContain('Documents.Pick');
});

it('ships native code for every declared platform', function () use ($root) {
    expect($root.'/resources/android/DocumentsFunctions.kt')->toBeFile()
        ->and($root.'/resources/ios/DocumentsFunctions.swift')->toBeFile();
});

it('ships the PHP surface', function () use ($root) {
    expect($root.'/src/DocumentsServiceProvider.php')->toBeFile()
        ->and($root.'/src/Documents.php')->toBeFile()
        ->and($root.'/src/Facades/Documents.php')->toBeFile();
});

it('is a nativephp-plugin composer package', function () use ($root) {
    $composer = json_decode(file_get_contents($root.'/composer.json'), true);

    expect($composer['type'])->toBe('nativephp-plugin')
        ->and($composer['extra']['nativephp']['manifest'])->toBe('nativephp.json')
        ->and($composer['extra']['laravel']['providers'])
        ->toContain('StudyLink\\Documents\\DocumentsServiceProvider');
});

it('has a class file for every declared event', function () use ($root) {
    $manifest = json_decode(file_get_contents($root.'/nativephp.json'), true);

    foreach ($manifest['events'] ?? [] as $event) {
        $relative = str_replace(['StudyLink\\Documents\\', '\\'], ['', '/'], $event);

        expect($root.'/src/'.$relative.'.php')->toBeFile();
    }
});
