package com.piash.motionpdf

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

object Lang {
    var bangla by mutableStateOf(false)
}

/** The Bangla words for the main screens. Anything not listed stays in English. */
fun t(text: String): String = if (Lang.bangla) words[text] ?: text else text

private val words = mapOf(
    "New PDF file" to "নতুন পিডিএফ ফাইল",
    "New Excel sheet" to "নতুন এক্সেল শিট",
    "New presentation" to "নতুন প্রেজেন্টেশন",
    "Phone storage (file manager)" to "ফোন স্টোরেজ (ফাইল ম্যানেজার)",
    "Sync folders now" to "ফোল্ডার সিঙ্ক করুন",
    "Add folder" to "ফোল্ডার যোগ করুন",
    "Home" to "হোম", "Files" to "ফাইল", "Tools" to "টুলস", "Favorites" to "পছন্দ", "Settings" to "সেটিংস",
    "Good morning" to "সুপ্রভাত", "Good afternoon" to "শুভ অপরাহ্ন", "Good evening" to "শুভ সন্ধ্যা",
    "Search your documents..." to "ডকুমেন্ট খুঁজুন...", "Recently Added" to "সম্প্রতি যোগ করা",
    "View your latest files in one place" to "নতুন ফাইলগুলো এক জায়গায় দেখুন", "All Documents" to "সব ডকুমেন্ট",
    "See all" to "সব দেখুন", "Quick actions" to "দ্রুত কাজ", "Categories" to "বিভাগ", "Storage" to "স্টোরেজ",
    "Open PDF" to "PDF খুলুন", "Edit PDF" to "PDF সম্পাদনা", "Scan" to "স্ক্যান", "Convert" to "রূপান্তর",
    "Merge" to "একত্র", "Compress" to "ছোট করুন", "PDF files" to "PDF ফাইল", "Word documents" to "Word ডকুমেন্ট",
    "Excel files" to "Excel ফাইল", "PowerPoint" to "পাওয়ারপয়েন্ট", "Images" to "ছবি", "Recently edited" to "সম্প্রতি সম্পাদিত",
    "Recent activity" to "শেষ কাজ", "Recent" to "সাম্প্রতিক", "Search" to "খুঁজুন", "Back" to "পেছনে",
    "All" to "সব", "Today" to "আজ", "This week" to "এই সপ্তাহ", "Documents" to "ডকুমেন্ট", "Folders" to "ফোল্ডার",
    "Name" to "নাম", "Date" to "তারিখ", "Type" to "ধরন", "Size" to "আকার", "New folder" to "নতুন ফোল্ডার",
    "Grid view" to "গ্রিড", "List view" to "তালিকা", "Select" to "বাছাই", "Done" to "সম্পন্ন", "Cancel" to "বাতিল",
    "Delete" to "মুছুন", "Move" to "সরান", "Share" to "শেয়ার", "Open" to "খুলুন", "Save" to "সেভ",
    "Properties" to "বৈশিষ্ট্য", "Pages" to "পৃষ্ঠা", "Created" to "তৈরি", "Author" to "লেখক",
    "Theme" to "থিম", "Language" to "ভাষা", "Default view" to "ডিফল্ট ভিউ", "Night reading" to "রাতের পড়া",
    "Default save folder" to "সেভ করার জায়গা", "Autosave" to "অটো সেভ", "Cache" to "ক্যাশ", "About MOTION PDF" to "MOTION PDF সম্পর্কে",
    "Continuous" to "ধারাবাহিক", "Single page" to "এক পৃষ্ঠা", "On" to "চালু", "Off" to "বন্ধ", "Clear" to "পরিষ্কার",
    "System" to "সিস্টেম", "Light" to "লাইট", "Dark" to "ডার্ক", "Get Started →" to "শুরু করুন →",
    "Scan document" to "ডকুমেন্ট স্ক্যান", "OCR text" to "লেখা পড়ুন (OCR)", "Merge PDF" to "PDF একত্র", "Split PDF" to "PDF ভাগ",
    "Compress PDF" to "PDF ছোট করুন", "Protect PDF" to "PDF সুরক্ষা", "Image to PDF" to "ছবি থেকে PDF",
    "PDF to Word" to "PDF থেকে Word", "PDF to Image" to "PDF থেকে ছবি", "Signature" to "স্বাক্ষর",
    "Edit text" to "লেখা সম্পাদনা", "Edit image" to "ছবি সম্পাদনা", "Annotate" to "মার্ক করুন", "Manage pages" to "পৃষ্ঠা সাজান",
    "Add text" to "লেখা যোগ", "Find and replace" to "খুঁজে বদলান", "Highlight" to "হাইলাইট", "Underline" to "আন্ডারলাইন",
    "Insert" to "যোগ", "Replace" to "বদলান", "Crop" to "ক্রপ", "Resize" to "আকার", "Rotate" to "ঘোরান",
    "Recognize text" to "লেখা শনাক্ত", "Study and more" to "পড়াশোনা ও অন্যান্য", "Notes" to "নোট", "Study" to "পড়াশোনা"
)
