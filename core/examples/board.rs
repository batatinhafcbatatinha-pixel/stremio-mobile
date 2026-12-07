//! Runs the app's core on the PC and prints the home screen's view:
//! `cargo run --features app --example board -- <data dir>`

use stremio_mobile::app::runtime;

fn main() {
    let dir = std::env::args().nth(1).unwrap_or_else(|| "target/board-data".to_owned());
    runtime::set_listener(|json| eprintln!("event {}", &json[..json.len().min(300)]));
    runtime::init(dir.into()).expect("init");
    runtime::dispatch(r#"{"field":"board","action":{"action":"Load","args":{"model":"CatalogsWithExtra","args":{"type":null,"extra":[]}}}}"#).unwrap();
    runtime::dispatch(r#"{"field":"board","action":{"action":"CatalogsWithExtra","args":{"action":"LoadRange","args":{"start":0,"end":5}}}}"#).unwrap();
    for _ in 0..10 {
        std::thread::sleep(std::time::Duration::from_secs(1));
        let board = runtime::state("board").unwrap();
        println!("board: {board}");
    }
}
