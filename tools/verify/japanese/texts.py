#!/usr/bin/env python3
"""The Japanese sentences the frontend is held against.

Chosen for the things the labels carry: a plain declarative, a question (the
E field's question flag), a comma (a pau), a long vowel and a small っ (the
geminate closure), a ん (the moraic nasal), katakana, and a number.
"""
TEXTS = [
    "こんにちは。",
    "今日はいい天気ですね。",
    "これは何ですか？",
    "東京に行きます、明日。",
    "学校がっこうへ行きましょう。",
    "コーヒーを飲みます。",
    "すみません、駅はどこですか？",
    "りんごを3つください。",
]

if __name__ == "__main__":
    print("\n".join(TEXTS))
