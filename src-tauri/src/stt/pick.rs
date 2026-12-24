//! With several languages picked, mixed mode hears English about 1.5x worse than the English model
//! ("ball knowledge" came back as "bald knowledge"). So each picked language's own model hears the
//! take too, and mixed mode only wins when two languages were really spoken.
//! Same rule as Android `TakePicker.kt`; both have the same tests.

use super::deepgram::stray_script;

/// One recognized word; times are seconds into the recording. `language` is only known in mixed mode.
#[derive(Debug, Clone, Default, PartialEq)]
pub struct HeardWord {
    pub language: String,
    pub text: String,
    pub confidence: f64,
    pub start: f64,
    pub end: f64,
}

/// Most own-language models run beside mixed mode; more would mostly cost upload time.
pub const MAX_MODELS: usize = 3;
const SLACK: f64 = 0.15;
const MARGIN: f64 = 0.05;
const MIN_WORDS_RATIO: f64 = 0.6;
const SAME_WORDS: f64 = 0.7;
const SURE: f64 = 0.7;
/// How much surer than the main language another one must be when mixed mode never heard it.
const LEAD: f64 = 0.1;

/// Which of `picked`'s models to use instead of mixed mode, or None to keep mixed mode.
/// `own[i]` is what the model of `picked[i]` heard (empty when it failed).
pub fn pick(mixed: &[HeardWord], own: &[&[HeardWord]], picked: &[String]) -> Option<usize> {
    let main = own.first().copied().filter(|w| covers(mixed, w)).unwrap_or(&[]);
    let candidate = |i: usize| !own[i].is_empty() && (i == 0 || believable(&picked[i], own[i], main, mixed, picked));
    let surest = |keep: &dyn Fn(&[HeardWord]) -> bool| {
        own.iter()
            .enumerate()
            .filter(|(i, w)| candidate(*i) && keep(w))
            .max_by(|a, b| mean(a.1).total_cmp(&mean(b.1)))
            .map(|(i, _)| i)
    };
    if mixed.is_empty() {
        return surest(&|_| true);
    }
    // A word in a script nobody picked means mixed mode was guessing, so it can't win on confidence.
    let stray = mixed.iter().any(|w| stray_script(&w.text, picked));
    if own.iter().enumerate().any(|(i, w)| candidate(i) && half_heard(mixed, w)) || (!stray && two_scripts(mixed)) {
        return None;
    }
    surest(&|w| covers(mixed, w)).filter(|&i| stray || mean(own[i]) >= mean(mixed) - MARGIN)
}

/// A short English take can sound like Russian to the Russian model ("Yeah, for sure" → "Я ФШО").
fn believable(lang: &str, own: &[HeardWord], main: &[HeardWord], mixed: &[HeardWord], picked: &[String]) -> bool {
    let base = |l: &str| l.split('-').next().unwrap_or("").to_string();
    let same_alphabet = !other_alphabet(own, picked) || other_alphabet(mixed, picked);
    let heard_in_mixed = mixed.iter().any(|w| base(&w.language) == base(lang));
    same_alphabet && (heard_in_mixed || mean(own) >= mean(main) + LEAD)
}

/// Has a word in a picked language's own, non-Latin alphabet.
fn other_alphabet(words: &[HeardWord], picked: &[String]) -> bool {
    words.iter().any(|w| stray_script(&w.text, &[]) && !stray_script(&w.text, picked))
}

fn mean(words: &[HeardWord]) -> f64 {
    if words.is_empty() {
        return 0.0;
    }
    words.iter().map(|w| w.confidence).sum::<f64>() / words.len() as f64
}

fn overlaps(word: &HeardWord, others: &[HeardWord]) -> bool {
    others.iter().any(|o| o.start < word.end + SLACK && o.end > word.start - SLACK)
}

/// Heard something everywhere mixed mode did, so no sentence would go missing.
fn covers(mixed: &[HeardWord], own: &[HeardWord]) -> bool {
    own.len() as f64 >= mixed.len() as f64 * MIN_WORDS_RATIO && mixed.iter().all(|w| overlaps(w, own))
}

/// This model agreed on part of the take and stayed silent on the rest: two languages were spoken.
fn half_heard(mixed: &[HeardWord], own: &[HeardWord]) -> bool {
    let heard: Vec<_> = mixed.iter().filter(|w| overlaps(w, own)).collect();
    if heard.len() < 3 || mixed.len() - heard.len() < 2 {
        return false;
    }
    let own_words: std::collections::HashSet<String> = own.iter().map(|w| plain(&w.text)).collect();
    let same = heard.iter().filter(|w| own_words.contains(&plain(&w.text))).count();
    same as f64 >= heard.len() as f64 * SAME_WORDS
}

/// Latin and another alphabet together, and the rarer one was heard clearly.
fn two_scripts(words: &[HeardWord]) -> bool {
    let (latin, other): (Vec<HeardWord>, Vec<HeardWord>) = words
        .iter()
        .filter(|w| w.text.chars().any(char::is_alphabetic))
        .cloned()
        .partition(|w| !stray_script(&w.text, &[]));
    let rarer = if other.len() < latin.len() { other } else { latin };
    !rarer.is_empty() && mean(&rarer) >= SURE
}

fn plain(word: &str) -> String {
    word.to_lowercase().chars().filter(|c| c.is_alphanumeric()).collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    /// One word per half second.
    fn take(text: &str, confidence: f64) -> Vec<HeardWord> {
        tagged(text, confidence, "")
    }

    fn tagged(text: &str, confidence: f64, language: &str) -> Vec<HeardWord> {
        text.split(' ')
            .enumerate()
            .map(|(i, w)| HeardWord { language: language.into(), text: w.into(), confidence, start: i as f64 * 0.5, end: i as f64 * 0.5 + 0.4 })
            .collect()
    }

    fn langs(codes: &[&str]) -> Vec<String> {
        codes.iter().map(|c| c.to_string()).collect()
    }

    #[test]
    fn plain_speech_uses_that_languages_model() {
        let en_ru = langs(&["en", "ru"]);
        let (english, noise) = (take("he has ball knowledge", 0.95), take("хи хэз бол нолич", 0.55));
        assert_eq!(pick(&take("he has bald knowledge", 0.80), &[&english, &noise], &en_ru), Some(0));
        let (ya, russian) = (take("ya", 0.4), take("я приду завтра", 0.97));
        assert_eq!(pick(&take("я приду завтро", 0.90), &[&ya, &russian], &en_ru), Some(1));
    }

    #[test]
    fn two_languages_in_one_take_keep_mixed_mode() {
        let mixed = take("okay tell him this mándame el archivo hoy", 0.9);
        let (half, garbled) = (take("okay tell him this", 0.99), take("oque tel jim dis mándame el archivo hoy", 0.93));
        assert_eq!(pick(&mixed, &[&half, &garbled], &langs(&["en", "es"])), None);
        let english = take("skin me pull request", 0.95);
        assert_eq!(pick(&take("скинь мне pull request", 0.9), &[&english], &langs(&["en", "ru"])), None);
    }

    #[test]
    fn one_stray_foreign_word_hands_the_take_to_a_picked_language() {
        assert_eq!(pick(&take("సండ్ it", 0.99), &[&take("send it", 0.7)], &langs(&["en", "ru"])), Some(0));
    }

    #[test]
    fn short_english_never_turns_into_the_other_language() {
        let mixed = tagged("yeah for sure", 0.8, "en");
        let got = pick(&mixed, &[&take("yeah sure", 0.7), &take("я фшо да", 0.99)], &langs(&["en", "ru"]));
        assert_ne!(got, Some(1));
        // Same alphabet: only when mixed mode heard it too, or it is clearly surer.
        let (en_es, spanish, english) = (langs(&["en", "es"]), take("ya por si", 0.75), take("yeah for sure", 0.7));
        assert_ne!(pick(&mixed, &[&english, &spanish], &en_es), Some(1));
        assert_eq!(pick(&tagged("ya por sí", 0.7, "es"), &[&english, &spanish], &en_es), Some(1));
        assert_eq!(pick(&tagged("ya por sí", 0.7, "en"), &[&take("yeah for sure", 0.5), &spanish], &en_es), Some(1));
    }

    #[test]
    fn an_unsure_model_does_not_replace_mixed_mode() {
        let en_ru = langs(&["en", "ru"]);
        assert_eq!(pick(&take("send the file now", 0.95), &[&take("sand a while no", 0.6)], &en_ru), None);
        assert_eq!(pick(&take("send the file now", 0.95), &[], &en_ru), None);
        assert_eq!(pick(&[], &[&take("yes", 0.8)], &en_ru), Some(0));
    }
}
