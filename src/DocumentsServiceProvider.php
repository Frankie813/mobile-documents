<?php

namespace StudyLink\Documents;

use Illuminate\Support\ServiceProvider;

class DocumentsServiceProvider extends ServiceProvider
{
    public function register(): void
    {
        $this->app->singleton(Documents::class, fn (): Documents => new Documents);
    }
}
