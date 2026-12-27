//! The other films of a film's franchise (Dune, The Lord of the Rings), from
//! Wikidata's "part of the series": free and without a key. Cinemeta has none.

use std::time::Duration;

use serde_json::{json, Value};

/// Marvel's has more than fifty.
const MOST: usize = 60;

fn query(imdb: &str, portuguese: bool) -> String {
    let languages = if portuguese { "pt-br,pt,mul,en" } else { "en,mul,pt" };
    format!(
        "SELECT ?imdb ?itemLabel (MIN(?date) AS ?first) WHERE {{ \
         ?film wdt:P345 \"{imdb}\"; wdt:P179 ?series. \
         ?item wdt:P179 ?series; wdt:P345 ?imdb; wdt:P577 ?date; wdt:P31/wdt:P279* wd:Q11424. \
         SERVICE wikibase:label {{ bd:serviceParam wikibase:language \"{languages}\". }} \
         }} GROUP BY ?imdb ?itemLabel ORDER BY ?first LIMIT {MOST}"
    )
}

pub(super) fn is_imdb(id: &str) -> bool {
    id.strip_prefix("tt").is_some_and(|n| !n.is_empty() && n.chars().all(|c| c.is_ascii_digit()))
}

/// The answer's films but `imdb` itself, as the previews of view.rs.
fn films(answer: &Value, imdb: &str) -> Vec<Value> {
    let mut seen = vec![imdb.to_owned()];
    let mut films = Vec::new();
    for row in answer["results"]["bindings"].as_array().into_iter().flatten() {
        let (Some(id), Some(name)) = (row["imdb"]["value"].as_str(), row["itemLabel"]["value"].as_str()) else { continue };
        // Without a name in these languages the label is Wikidata's own number.
        let nameless = name.strip_prefix('Q').is_some_and(|n| !n.is_empty() && n.chars().all(|c| c.is_ascii_digit()));
        if !is_imdb(id) || nameless || seen.iter().any(|s| s == id) {
            continue;
        }
        seen.push(id.to_owned());
        films.push(json!({
            "id": id,
            "type": "movie",
            "name": name,
            "poster": format!("https://images.metahub.space/poster/small/{id}/img"),
            "releaseInfo": row["first"]["value"].as_str().and_then(|date| date.get(..4)).unwrap_or(""),
        }));
    }
    films
}

/// Oldest first; empty when the film is of no franchise, or without an answer.
pub async fn of(imdb: &str, portuguese: bool) -> Vec<Value> {
    if !is_imdb(imdb) {
        return Vec::new();
    }
    let url = format!("https://query.wikidata.org/sparql?format=json&query={}", urlencoding::encode(&query(imdb, portuguese)));
    let answer = async {
        let request = super::env::HTTP.get(url).header("Accept", "application/sparql-results+json");
        let text = request.timeout(Duration::from_secs(20)).send().await.ok()?.error_for_status().ok()?.text().await.ok()?;
        serde_json::from_str::<Value>(&text).ok()
    };
    answer.await.map(|answer| films(&answer, imdb)).unwrap_or_default()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_other_films_once_each() {
        let row = |id: &str, name: &str, date: &str| json!({"imdb": {"value": id}, "itemLabel": {"value": name}, "first": {"value": date}});
        let answer = json!({"results": {"bindings": [
            row("tt1160419", "Duna", "2021-09-03T00:00:00Z"),
            row("tt15239678", "Duna: Parte Dois", "2024-02-27T00:00:00Z"),
            row("tt15239678", "Duna: Parte Dois", "2024-02-28T00:00:00Z"),
            row("tt31378509", "Q123", "2026-12-02T00:00:00Z"),
        ]}});
        let films = films(&answer, "tt1160419");
        assert_eq!(films.len(), 1);
        assert_eq!(films[0]["name"], "Duna: Parte Dois");
        assert_eq!(films[0]["releaseInfo"], "2024");
        assert!(super::films(&Value::Null, "tt1160419").is_empty());
    }
}
