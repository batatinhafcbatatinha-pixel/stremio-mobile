//! The languages a source is heard in, from what the addon wrote, and the
//! language a title was made in (Wikidata). The same rules as stremio-tv and
//! stremio-web's audioLanguages.js; Android and iPhone call it by its bridge.
//! No regexes: this crate has none.

use std::collections::HashMap;
use std::sync::{LazyLock, Mutex};
use std::time::Duration;

use serde_json::Value;

/// More flags than this are the subtitles' (a release with 24 was one film in English).
const MOST_FLAGS: usize = 5;

const COUNTRIES: &[(&str, &str)] = &[
    ("BR", "pt-BR"), ("PT", "pt"), ("GB", "en"), ("US", "en"), ("ES", "es"), ("MX", "es-MX"), ("FR", "fr"), ("DE", "de"), ("IT", "it"),
    ("JP", "ja"), ("KR", "ko"), ("CN", "zh"), ("TW", "zh"), ("RU", "ru"), ("UA", "uk"), ("IN", "hi"), ("NL", "nl"), ("PL", "pl"),
    ("TR", "tr"), ("SE", "sv"), ("DK", "da"), ("NO", "no"), ("FI", "fi"), ("CZ", "cs"), ("HU", "hu"), ("RO", "ro"), ("GR", "el"),
];
/// Only when the addon gives no flags (Torrentio reads these words itself).
const WORDS: &[(&[&str], &str)] = &[
    (&["eng", "english", "ingles", "inglês"], "en"),
    (&["ita", "italian"], "it"),
    (&["french", "truefrench", "vff", "vfq"], "fr"),
    (&["castellano", "spanish", "español", "espanol"], "es"),
    (&["latino"], "es-MX"),
    (&["german"], "de"),
    (&["hindi"], "hi"),
    (&["rus", "russian"], "ru"),
    (&["japanese", "jpn"], "ja"),
    (&["korean", "kor"], "ko"),
];

fn flags(text: &str) -> Vec<String> {
    let mut found = Vec::new();
    let mut first: Option<char> = None;
    for c in text.chars() {
        let letter = match c {
            '\u{1F1E6}'..='\u{1F1FF}' => char::from(b'A' + (c as u32 - 0x1F1E6) as u8),
            _ => {
                first = None;
                continue;
            }
        };
        match first.take() {
            None => first = Some(letter),
            Some(a) => {
                let country = format!("{a}{letter}");
                let language = COUNTRIES.iter().find(|(c, _)| *c == country).map(|(_, l)| (*l).to_owned());
                found.push(language.unwrap_or(country));
            }
        }
    }
    found
}

/// Lower-case words of a line; "pt-br" stays as "pt", "br".
fn words(line: &str) -> Vec<String> {
    line.split(|c: char| !c.is_alphanumeric()).filter(|w| !w.is_empty()).map(str::to_lowercase).collect()
}

fn is_subs(word: &str) -> bool {
    matches!(word, "sub" | "subs" | "subbed" | "subtitle" | "subtitles" | "multisub" | "multisubs")
}

/// `original`: the title's own language, when known. A release that says
/// nothing carries it, and "dual" is it plus a dub.
pub fn heard(text: &str, original: Option<&str>) -> Vec<String> {
    let all = text.lines().map(words).collect::<Vec<_>>();
    // "Sub ITA ENG", "multisub (ita eng)": the languages after it are of the subtitles.
    let spoken: Vec<&[String]> = all.iter().map(|line| &line[..line.iter().position(|w| is_subs(w)).unwrap_or(line.len())]).collect();
    let says = |options: &[&str]| spoken.iter().any(|line| line.iter().any(|w| options.contains(&w.as_str())));
    let pair = |lines: &[&[String]], a: &str, b: &str| lines.iter().any(|line| line.windows(2).any(|w| w[0] == a && w[1] == b));
    let whole: Vec<&[String]> = all.iter().map(Vec::as_slice).collect();
    let anywhere = |options: &[&str]| all.iter().any(|line| line.iter().any(|w| options.contains(&w.as_str())));

    let dubbed = says(&["dublado", "dublada", "nacional", "ptbr", "brazilian"])
        || pair(&spoken, "pt", "br") || pair(&spoken, "português", "br") || pair(&spoken, "portugues", "br");
    let subtitled = anywhere(&["legendado", "legendada", "leg"]);
    let european = anywhere(&["portugal", "ptpt"]) || pair(&whole, "pt", "pt") || pair(&whole, "european", "portuguese");
    // "Dual", "Multi Audio"; "Multi Subs" is not.
    let dual = all.iter().zip(&spoken).any(|(line, spoken)| {
        spoken.iter().enumerate().any(|(i, w)| matches!(w.as_str(), "dual" | "multi") && !line.get(i + 1).is_some_and(|next| is_subs(next)))
    });

    let listed = flags(text);
    let distinct = listed.iter().collect::<std::collections::HashSet<_>>().len();
    let mut found: Vec<String> = if listed.is_empty() {
        WORDS.iter().filter(|(options, _)| says(options)).map(|(_, language)| (*language).to_owned()).collect()
    } else if distinct > MOST_FLAGS {
        Vec::new()
    } else {
        listed
    };
    if dubbed {
        found.insert(0, "pt-BR".into());
    } else if subtitled {
        found.retain(|l| l != "pt" && l != "pt-BR");
    }
    if anywhere(&["vostfr", "subfrench"]) {
        found.retain(|l| l != "fr");
    }
    // Addons write Portugal's flag for any Portuguese, and it is nearly always Brazil's.
    for language in found.iter_mut().filter(|l| *l == "pt") {
        *language = if european && !dubbed { "pt-PT" } else { "pt-BR" }.into();
    }
    if found.is_empty() && text.chars().any(|c| ('\u{0400}'..='\u{04FF}').contains(&c)) {
        found.push("ru".into());
    }
    if let Some(original) = original.filter(|_| found.is_empty() || dual) {
        found.push(original.to_owned());
    }
    let mut once: Vec<String> = Vec::new();
    for language in found {
        if !once.contains(&language) {
            once.push(language);
        }
    }
    // Brazilian Portuguese first, then the original; the rest as written.
    once.sort_by_key(|l| if l == "pt-BR" { 0 } else if Some(l.as_str()) == original { 1 } else { 2 });
    once
}

/// A language's flag, as an emoji; its code when it has none here.
pub fn flag(language: &str) -> String {
    let country = match language {
        "en" => "GB",
        // The flags an addon wrote that are no language above.
        code if code.len() == 2 && code.bytes().all(|b| b.is_ascii_uppercase()) => code,
        code => match COUNTRIES.iter().find(|(_, l)| *l == code) {
            Some((country, _)) => country,
            None if code == "pt-PT" => "PT",
            None => return code.to_uppercase(),
        },
    };
    country.chars().filter_map(|c| char::from_u32(0x1F1E6 + c as u32 - 'A' as u32)).collect()
}

/// The flags of each source of a title, from their texts. An empty `imdb`
/// does not wait for Wikidata: only what the texts say.
pub async fn flags_of(imdb: &str, texts: &[String]) -> Vec<Vec<String>> {
    let original = original(imdb).await;
    texts.iter().map(|text| heard(text, original.as_deref()).iter().map(|l| flag(l)).collect()).collect()
}

fn language_of(answer: &Value) -> Option<String> {
    let row = &answer["results"]["bindings"][0];
    if let Some(code) = row["code"]["value"].as_str() {
        return Some(match code {
            "pt" => "pt-BR".into(),
            "nb" | "nn" => "no".into(),
            code => code.to_owned(),
        });
    }
    // When it has no language: Breaking Bad.
    let language = match row["country"]["value"].as_str()? {
        "US" | "GB" | "AU" | "CA" => "en",
        "BR" => "pt-BR",
        "PT" => "pt-PT",
        "ES" => "es",
        "MX" | "AR" => "es-MX",
        "FR" => "fr",
        "DE" => "de",
        "IT" => "it",
        "JP" => "ja",
        "KR" => "ko",
        "CN" => "zh",
        "RU" => "ru",
        "TR" => "tr",
        _ => return None,
    };
    Some(language.into())
}

static KNOWN: LazyLock<Mutex<HashMap<String, Option<String>>>> = LazyLock::new(Default::default);

/// The language a title was made in; None when unknown or without an answer.
pub async fn original(imdb: &str) -> Option<String> {
    if !super::franchise::is_imdb(imdb) {
        return None;
    }
    if let Some(known) = KNOWN.lock().ok()?.get(imdb) {
        return known.clone();
    }
    let query = format!(
        "SELECT ?code ?country WHERE {{ ?film wdt:P345 \"{imdb}\". \
         OPTIONAL {{ ?film wdt:P364 ?language. ?language wdt:P218 ?code. }} \
         OPTIONAL {{ ?film wdt:P495 ?from. ?from wdt:P297 ?country. }} }} LIMIT 1"
    );
    let url = format!("https://query.wikidata.org/sparql?format=json&query={}", urlencoding::encode(&query));
    let request = super::env::HTTP.get(url).header("Accept", "application/sparql-results+json").timeout(Duration::from_secs(15));
    let text = request.send().await.ok()?.error_for_status().ok()?.text().await.ok()?;
    let language = language_of(&serde_json::from_str(&text).ok()?);
    if let Ok(mut known) = KNOWN.lock() {
        known.insert(imdb.to_owned(), language.clone());
    }
    language
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    fn en(text: &str) -> Vec<String> {
        heard(text, Some("en"))
    }

    // As Torrentio wrote them for Jumanji, Dune and Breaking Bad.
    #[test]
    fn the_flags_of_the_audio() {
        assert_eq!(en("Jumanji FRENCH DVDRIP 1996\n👤 33 💾 696.49 MB ⚙️ Torrent9\n🇫🇷"), ["fr"]);
        assert_eq!(en("Jumanji (1995) BDrip 720p Dublado dat2014\n👤 4\n🇬🇧 / 🇵🇹"), ["pt-BR", "en"]);
        assert_eq!(en("Jumanji (BDrip 1080p ENG-ITA-GER-SPA ) MultiSub x264\n👤 5\nMulti Subs / 🇬🇧 / 🇮🇹 / 🇪🇸 / 🇩🇪"), ["en", "it", "es", "de"]);
        assert_eq!(en("Filme 2020 PT-PT 1080p\n👤 5\n🇵🇹"), ["pt-PT"]);
        assert_eq!(en("Film [2021] BDRip\n👤 5\n🇷🇺 / 🇧🇬"), ["ru", "BG"]);
    }

    #[test]
    fn many_flags_are_subtitles_and_silence_is_the_original() {
        assert_eq!(en("Jumanji (1995) (1080p BluRay x265)\n🇬🇧 / 🇯🇵 / 🇷🇺 / 🇮🇹 / 🇵🇹 / 🇪🇸 / 🇰🇷"), ["en"]);
        assert_eq!(heard("Parasite.2019.1080p.BluRay.x264-GRP\n👤 5", Some("ko")), ["ko"]);
        assert!(heard("Dune.2021.1080p.BluRay.x264-GRP\n👤 5", None).is_empty());
        assert_eq!(en("Дюна / Dune [2021 WEB-DLRip]\n👤 66"), ["ru"]);
    }

    #[test]
    fn a_dual_has_the_original_too() {
        assert_eq!(en("Jumanji.1995.1080P-Dual-Lat\n👤 3\nDual Audio / 🇲🇽"), ["en", "es-MX"]);
        assert_eq!(en("Dune.2021.MULTi.1080p.BluRay\n👤 120\nMulti Audio / 🇫🇷"), ["en", "fr"]);
        assert_eq!(en("Filme.2020.Dublado.Dual.Áudio.1080p\n👤 3"), ["pt-BR", "en"]);
    }

    #[test]
    fn a_flag_for_each() {
        assert_eq!(["pt-BR", "pt-PT", "en", "es-MX", "ja", "BG", "ar"].map(flag), ["🇧🇷", "🇵🇹", "🇬🇧", "🇲🇽", "🇯🇵", "🇧🇬", "AR"]);
    }

    #[test]
    fn subtitles_are_not_audio() {
        assert_eq!(en("Filme 2020 1080p Legendado\n👤 3\n🇧🇷"), ["en"]);
        assert_eq!(en("Film 2020 1080p Sub ITA ENG"), ["en"]);
        assert_eq!(en("Film 2020 1080p x264 sub pt-br"), ["en"]);
    }

    #[test]
    fn the_original_language_or_the_country() {
        let row = |value: Value| json!({"results": {"bindings": [value]}});
        assert_eq!(language_of(&row(json!({"code": {"value": "ja"}, "country": {"value": "JP"}}))).as_deref(), Some("ja"));
        assert_eq!(language_of(&row(json!({"country": {"value": "US"}}))).as_deref(), Some("en"));
        assert_eq!(language_of(&json!({"results": {"bindings": []}})), None);
    }
}
