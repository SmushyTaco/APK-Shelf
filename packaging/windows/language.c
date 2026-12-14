// This runs before the JVM is installed. The MSI binary table carries the DLL and
// its read-only UTF-16 resources. No script engine, filesystem or network access.
#define _WIN32_WINNT 0x0601
#define WIN32_LEAN_AND_MEAN
#include <windows.h>
#include <msiquery.h>
#include "languages.h"

typedef const struct Catalog *Translation;

static BOOL equal(const WCHAR *a, const WCHAR *b) {
    return CompareStringOrdinal(a, -1, b, -1, TRUE) == CSTR_EQUAL;
}

static Translation exact(const WCHAR *tag) {
    for (size_t i = 0; i < ARRAYSIZE(catalogs); ++i)
        if (equal(tag, catalogs[i].tag)) return &catalogs[i];
    return NULL;
}

static Translation match(const WCHAR *value) {
    WCHAR tag[LOCALE_NAME_MAX_LENGTH];
    int n = lstrlenW(value);
    if (!n || n >= LOCALE_NAME_MAX_LENGTH) return NULL;
    for (int i = 0; i <= n; ++i) tag[i] = value[i] == L'_' ? L'-' : value[i];
    // Keep explicit script and private-use variants before trying shorter tags.
    for (;;) {
        Translation found = exact(tag);
        if (found) return found;
        // Regional Windows language packs and the matching APK Shelf varieties.
        if (equal(tag, L"ar-EG")) return exact(L"arz");
        if (equal(tag, L"ar-IQ")) return exact(L"acm");
        if (equal(tag, L"ar-SD")) return exact(L"apd");
        if (equal(tag, L"ar-TN")) return exact(L"aeb");
        if (equal(tag, L"ar-DZ")) return exact(L"arq");
        if (equal(tag, L"ar-MA")) return exact(L"ary");
        if (equal(tag, L"ar-LB") || equal(tag, L"ar-SY") || equal(tag, L"ar-JO") || equal(tag, L"ar-PS")) return exact(L"apc");
        if (equal(tag, L"ar-AE") || equal(tag, L"ar-QA") || equal(tag, L"ar-KW") || equal(tag, L"ar-BH")) return exact(L"afb");
        if (equal(tag, L"zh-TW") || equal(tag, L"zh-HK") || equal(tag, L"zh-MO")) return exact(L"zh-Hant");
        if (equal(tag, L"zh")) return exact(L"zh-Hans");
        if (equal(tag, L"sr")) return exact(L"sr-Cyrl");
        if (equal(tag, L"pt-Latn-BR")) return exact(L"pt-BR");
        if (equal(tag, L"fa-Arab-AF")) return exact(L"fa-AF");
        if (equal(tag, L"pt")) return exact(L"pt-PT");
        if (equal(tag, L"fa")) return exact(L"fa-IR");
        if (equal(tag, L"prs")) return exact(L"fa-AF");
        if (equal(tag, L"ku-Arab") || equal(tag, L"ku-IQ")) return exact(L"ckb");
        if (equal(tag, L"ku")) return exact(L"kmr");
        if (equal(tag, L"no")) return exact(L"nb");
        if (equal(tag, L"tl")) return exact(L"fil");
        if (equal(tag, L"iw")) return exact(L"he");
        while (n && tag[n-1] != L'-') --n;
        if (!n) return NULL;
        tag[--n] = 0;
    }
}

static Translation preferred(const WCHAR *languages) {
    while (languages && *languages) {
        Translation result = match(languages);
        if (result) return result;
        languages += lstrlenW(languages) + 1;
    }
    return NULL;
}

static Translation detect(void) {
    ULONG count = 0, length = 0;
    Translation result = NULL;
    if (GetUserPreferredUILanguages(MUI_LANGUAGE_NAME, &count, NULL, &length) && length && length <= 65536) {
        WCHAR *list = HeapAlloc(GetProcessHeap(), HEAP_ZERO_MEMORY, (length + 2) * sizeof(WCHAR));
        if (list) {
            if (GetUserPreferredUILanguages(MUI_LANGUAGE_NAME, &count, list, &length)) result = preferred(list);
            HeapFree(GetProcessHeap(), 0, list);
        }
    }
    if (!result) {
        WCHAR tag[LOCALE_NAME_MAX_LENGTH];
        if (LCIDToLocaleName(MAKELCID(GetUserDefaultUILanguage(), SORT_DEFAULT), tag, ARRAYSIZE(tag), 0))
            result = match(tag);
    }
    return result;
}

__declspec(dllexport) UINT WINAPI SelectLanguage(MSIHANDLE session) {
    WCHAR tag[LOCALE_NAME_MAX_LENGTH];
    DWORD size = ARRAYSIZE(tag);
    UINT rc = MsiGetPropertyW(session, L"SHELF_LANG", tag, &size);
    Translation selected = rc == ERROR_SUCCESS ? (size ? match(tag) : detect()) : NULL;
    if (!selected) selected = exact(L"en");
    if (!selected) return ERROR_INSTALL_FAILURE;
    for (size_t i = 0; i < ARRAYSIZE(keys); ++i) {
        rc = MsiSetPropertyW(session, keys[i], selected->strings[i]);
        if (rc != ERROR_SUCCESS) return rc;
    }
    return MsiSetPropertyW(session, L"ShelfLanguage", selected->tag);
}
