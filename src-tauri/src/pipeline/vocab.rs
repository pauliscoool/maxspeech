use crate::store::Store;
use std::collections::HashSet;

const COMMON_WORDS: &str = include_str!("../../../shared/dictation/common_words.txt");
const PURGE_KEY: &str = "dictionary_purge_v1";

pub fn common_words() -> HashSet<String> {
    COMMON_WORDS
        .lines()
        .filter(|l| !l.trim_start().starts_with('#'))
        .flat_map(str::split_whitespace)
        .map(str::to_lowercase)
        .collect()
}

/// A dictionary entry made only of everyday words ("What", "Do", "If they're") is learning junk:
/// it force-capitalizes those words everywhere and biases Deepgram toward them.
pub fn is_junk_dictionary_entry(entry: &str, common: &HashSet<String>) -> bool {
    let tokens: Vec<String> = entry
        .split(|c: char| !(c.is_alphanumeric() || c == '\'' || c == '\u{2019}'))
        .filter(|t| !t.is_empty())
        .map(|t| t.replace('\u{2019}', "'").to_lowercase())
        .collect();
    !tokens.is_empty() && tokens.iter().all(|t| common.contains(t) || t.chars().count() < 2)
}

/// Once per install: drop auto-learned junk from the dictionary and the learned substitutions.
pub fn purge_learned_junk(store: &Store) {
    if store.get_setting(PURGE_KEY).ok().flatten().is_some() {
        return;
    }
    let common = common_words();
    let mut removed = 0;
    for entry in store.get_dictionary().unwrap_or_default() {
        if is_junk_dictionary_entry(&entry.word, &common) && store.delete_dict_word(entry.id).is_ok() {
            removed += 1;
        }
    }
    let cleared = store.clear_substitutions().unwrap_or(0);
    log::info!("Dictionary purge: removed {removed} junk entries, {cleared} learned substitutions");
    let _ = store.set_setting(PURGE_KEY, "done");
}

/// Snippets, then the user's names. `on_screen`: names near the cursor, if they allow reading them.
/// Names are matched by English sound, so other languages only get exact spelling and capitals.
pub fn expand_macros(text: &str, store: &Store, english: bool, on_screen: &[String]) -> String {
    let snippets: Vec<(String, String)> = store
        .get_macros()
        .unwrap_or_default()
        .into_iter()
        .map(|m| (m.trigger, expand_template_vars(&m.expansion)))
        .collect();
    let dictionary: Vec<String> = store
        .get_dictionary()
        .unwrap_or_default()
        .into_iter()
        .map(|w| w.word)
        .collect();
    let text = super::faithful::expand_explicit(text, &dictionary, &snippets);
    if english {
        super::names::fix_names(&text, &[&dictionary, on_screen].concat())
    } else {
        text
    }
}

/// Names from the screen for a text that came back from the cloud, which never gets to see them.
pub fn spell_names(text: &str, store: &Store, on_screen: &[String]) -> String {
    let dictionary: Vec<String> = store.get_dictionary().unwrap_or_default().into_iter().map(|w| w.word).collect();
    super::names::fix_names(text, &[&dictionary, on_screen].concat())
}

/// Expand `{clipboard}`, `{date}`, `{time}` in snippet templates.
fn expand_template_vars(expansion: &str) -> String {
    let mut out = expansion.to_string();
    if out.contains("{clipboard}") {
        let clip = arboard::Clipboard::new()
            .ok()
            .and_then(|mut cb| cb.get_text().ok())
            .unwrap_or_default();
        out = out.replace("{clipboard}", &clip);
    }
    if out.contains("{date}") {
        let date = chrono::Local::now().format("%Y-%m-%d").to_string();
        out = out.replace("{date}", &date);
    }
    if out.contains("{time}") {
        let time = chrono::Local::now().format("%H:%M").to_string();
        out = out.replace("{time}", &time);
    }
    out
}

#[cfg(test)]
mod tests {
    #[test]
    fn junk_entries_are_everyday_words_only() {
        let common = super::common_words();
        for junk in ["What", "Do", "If they're", "they\u{2019}re"] {
            assert!(super::is_junk_dictionary_entry(junk, &common), "{junk}");
        }
        for keep in ["CurseForge", "Sarah Connor", "Tailscale"] {
            assert!(!super::is_junk_dictionary_entry(keep, &common), "{keep}");
        }
    }

    use super::super::faithful::expand_explicit;

    #[test]
    fn plural_s_glued_onto_a_dictionary_acronym_slides_back() {
        let dict = vec!["MD".to_string()];
        assert_eq!(
            expand_explicit("Save it on your agent SMD, please.", &dict, &[]),
            "Save it on your agents MD, please."
        );
        assert_eq!(expand_explicit("in the agent SMD", &dict, &[]), "in the agents MD");
        // An everyday word before it, a real "SMD" in the dictionary, or no MD entry: unchanged.
        assert_eq!(expand_explicit("it said SMD Like", &dict, &[]), "it said SMD Like");
        assert_eq!(
            expand_explicit("the agent SMD", &["MD".into(), "SMD".into()], &[]),
            "the agent SMD"
        );
        assert_eq!(expand_explicit("the agent SMD", &[], &[]), "the agent SMD");
    }

    #[test]
    fn ordinary_words_and_product_guesses_are_unchanged() {
        let input = "then get hub Covenant court 10 times";
        assert_eq!(expand_explicit(input, &[], &[]), input);
    }

    #[test]
    fn snippets_expand_mid_sentence_and_spare_contractions() {
        let snippets = vec![
            ("my calendly link".into(), "calendly.com/you/invite-name".into()),
            ("Dawn".into(), "Don".into()),
        ];
        assert_eq!(
            expand_explicit("Send it to my calendly link thanks", &[], &snippets),
            "Send it to calendly.com/you/invite-name thanks"
        );
        assert_eq!(expand_explicit("Dawn's car", &[], &snippets), "Don's car");
        assert_eq!(expand_explicit("I don't know", &[], &snippets), "I don't know");
    }

    #[test]
    fn explicit_expansions_use_whole_words_and_longest_first() {
        let snippets = vec![
            ("sign".into(), "X".into()),
            ("sign off".into(), "Regards".into()),
        ];
        assert_eq!(
            expand_explicit("sign off signal", &[], &snippets),
            "Regards signal"
        );
        assert_eq!(
            expand_explicit("maxspeech then", &["MaxSpeech".into(), "Than".into()], &[]),
            "MaxSpeech then"
        );
    }
}
