#!/usr/bin/env python3
"""The texts tools/verify/cld2tables/run.sh detects over, one per line.

    gen_corpus.py app/src/main/assets/piper/test_sentences.tsv > corpus.txt

Three parts, all of them text this app really reads:

  1. Every harness corpus already in the tree -- the segmenter's generated
     cases, the stress file, and the two extra.txt files -- so this harness
     covers what the others cover.
  2. Piper's own test sentence for each of its 40 languages, from the app's
     own asset.
  3. One ordinary sentence for every language the app's script/hint ladder
     names (kScriptLangPairs in tts_engine_core.cpp) plus the languages around
     them, and the short texts a screen reader is actually asked about:
     labels, contact names, notification lines, numbers, mixed scripts,
     punctuation alone.

Escapes (\\n, \\t, \\0, \\\\) are written the way the other harnesses write
them and undone by probe.cpp. A missing corpus input stops the run and names
its path (2026-12-23): the corpus is fixed, so 703 texts means 703.
"""
import os
import sys


def main(argv):
    if len(argv) != 2:
        sys.stderr.write(__doc__)
        return 2
    asset = argv[1]
    root = os.path.dirname(os.path.dirname(os.path.dirname(os.path.dirname(
        os.path.abspath(__file__)))))
    out = []

    def add(t):
        t = t.replace("\r", " ")
        if not t.strip():
            return
        out.append(t.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n"))

    # A MISSING INPUT IS AN ERROR, NOT A SMALLER CORPUS (2026-12-23). These three
    # used to be skipped when absent, and the asset below with them, so a partial
    # checkout measured 605 texts instead of 703 and printed a perfectly green
    # comparison with different numbers (157/0/54/294 against 178/0/57/344). A
    # measurement that quietly changes its own corpus is worse than one that
    # fails: 703 means 703, or this stops and names the path.
    counts = []
    for p in ["tools/verify/autottslog/stress.txt", "tools/verify/corpus/oldnew-extra.txt",
              "tools/verify/corpus/corebytes-extra.txt"]:
        path = os.path.join(root, p)
        if not os.path.exists(path):
            sys.stderr.write("missing corpus input: %s\n"
                             "the harness measures a fixed corpus, so a missing input "
                             "is an error rather than a smaller run\n" % path)
            return 2
        n = 0
        for line in open(path, encoding="utf-8"):
            if line.startswith("# "):
                continue
            add(line.rstrip("\n"))
            n += 1
        counts.append((p, n))

    src = open(os.path.join(root, "tools/verify/segmenter/gen_cases.py"),
               encoding="utf-8").read()
    g = {}
    exec(src[:src.index("\nout=[]")], g)
    for t in g["TEXTS"]:
        add(t)

    if not os.path.exists(asset):
        sys.stderr.write("missing corpus input: %s\n"
                         "the harness measures a fixed corpus, so a missing input "
                         "is an error rather than a smaller run\n" % asset)
        return 2
    n = 0
    for line in open(asset, encoding="utf-8"):
        if "\t" in line:
            add(line.rstrip("\n").split("\t", 1)[1])
            n += 1
    counts.append((asset, n))

    for t in SENT:
        add(t)
        add(t + " " + t)

    # WHERE THE TEXTS CAME FROM, on stderr (stdout is the corpus itself). The
    # count is the one the CMakeLists note quotes, so a run that measures a
    # different number of texts says so before it measures anything.
    sys.stderr.write("corpus: %d texts (%s)\n" %
                     (len(out), ", ".join("%s %d" % (p, n) for p, n in counts)))
    sys.stdout.write("\n".join(out) + "\n")
    return 0


# A sentence per language, then the short texts. Same list the measurement in
# CMakeLists.txt ("THE CLD2 TABLES ARE NOT SHRINKABLE") was taken over.
SENT = [
 "The meeting has been moved to Thursday at four in the afternoon.",
 "Battery is at 85 percent and charging.",
 "El tren sale a las ocho y media de la mañana desde la estación central.",
 "Le rendez-vous est reporté à jeudi prochain, à quinze heures.",
 "O comboio parte da estação central às oito e meia da manhã.",
 "Der Zug fährt um halb neun Uhr morgens vom Hauptbahnhof ab.",
 "Il treno parte dalla stazione centrale alle otto e mezza del mattino.",
 "Chuyến tàu khởi hành từ ga trung tâm lúc tám giờ ba mươi phút sáng.",
 "Kereta berangkat dari stasiun pusat pukul delapan pagi.",
 "Tren sabah sekiz buçukta merkez istasyondan kalkıyor.",
 "De trein vertrekt om half negen 's ochtends vanaf het centraal station.",
 "Pociąg odjeżdża z dworca centralnego o wpół do dziewiątej rano.",
 "Trenul pleacă de la gara centrală la opt și jumătate dimineața.",
 "Vlak odjíždí z hlavního nádraží v půl deváté ráno.",
 "A vonat fél kilenckor indul a központi pályaudvarról.",
 "Tåget avgår från centralstationen klockan halv nio på morgonen.",
 "Toget afgår fra centralstationen klokken halv ni om morgenen.",
 "Toget går fra sentralstasjonen klokken halv ni om morgenen.",
 "Juna lähtee keskusasemalta puoli yhdeksältä aamulla.",
 "Vlak odchádza z hlavnej stanice o pol deviatej ráno.",
 "Vlak kreće s glavnog kolodvora u pola devet ujutro.",
 "Kereta api bertolak dari stesen pusat pada pukul lapan setengah pagi.",
 "Aalis ang tren mula sa sentral na istasyon nang alas-otso y medya ng umaga.",
 "Treni inaondoka kutoka kituo cha kati saa mbili na nusu asubuhi.",
 "Die trein vertrek om half nege die oggend vanaf die sentrale stasie.",
 "गाड़ी सुबह साढ़े आठ बजे मुख्य स्टेशन से चलेगी।",
 "गाडी सकाळी साडेआठ वाजता मध्यवर्ती स्थानकावरून निघेल.",
 "रेल सुबह साढे आठ बजे केन्द्रीय स्टेशनबाट छुट्छ।",
 "यानम् अष्टवादनपर्यन्तं केन्द्रीयस्थानकात् प्रस्थास्यति।",
 "ট্রেনটি সকাল সাড়ে আটটায় কেন্দ্রীয় স্টেশন থেকে ছাড়বে।",
 "ৰেলগাড়ীখন ৰাতিপুৱা সাড়ে আঠ বজাত কেন্দ্ৰীয় ষ্টেচনৰ পৰা ওলাব।",
 "ਰੇਲ ਗੱਡੀ ਸਵੇਰੇ ਸਾਢੇ ਅੱਠ ਵਜੇ ਕੇਂਦਰੀ ਸਟੇਸ਼ਨ ਤੋਂ ਚੱਲੇਗੀ।",
 "ટ્રેન સવારે સાડા આઠ વાગ્યે કેન્દ્રીય સ્ટેશનથી ઉપડશે.",
 "ଟ୍ରେନ୍ ସକାଳେ ଆଠଟା ତିରିଶ ମିନିଟରେ କେନ୍ଦ୍ରୀୟ ଷ୍ଟେସନରୁ ଛାଡ଼ିବ।",
 "ரயில் காலை எட்டரை மணிக்கு மத்திய நிலையத்திலிருந்து புறப்படும்.",
 "రైలు ఉదయం ఎనిమిదిన్నరకు కేంద్ర స్టేషన్ నుండి బయలుదేరుతుంది.",
 "ರೈಲು ಬೆಳಗ್ಗೆ ಎಂಟೂವರೆಗೆ ಕೇಂದ್ರ ನಿಲ್ದಾಣದಿಂದ ಹೊರಡುತ್ತದೆ.",
 "ട്രെയിൻ രാവിലെ എട്ടരയ്ക്ക് കേന്ദ്ര സ്റ്റേഷനിൽ നിന്ന് പുറപ്പെടും.",
 "දුම්රිය උදෑසන අටයි තිහට මධ්‍යම දුම්රිය ස්ථානයෙන් පිටත් වේ.",
 "القطار يغادر المحطة المركزية في الثامنة والنصف صباحاً.",
 "قطار ساعت هشت و نیم صبح از ایستگاه مرکزی حرکت می‌کند.",
 "ٹرین صبح ساڑھے آٹھ بجے مرکزی اسٹیشن سے روانہ ہوگی۔",
 "اورګاډی سهار اتو نیمې بجې له مرکزي سټیشن څخه ځي.",
 "ريل گاڏي صبح جو اڍائي وڳي مرڪزي اسٽيشن تان رواني ٿيندي.",
 "Поезд отправляется с центрального вокзала в половине девятого утра.",
 "Потяг вирушає з центрального вокзалу о пів на дев'яту ранку.",
 "Влакът тръгва от централната гара в осем и половина сутринта.",
 "Воз креће са главне станице у пола девет ујутру.",
 "Возот тргнува од централната станица во осум и половина наутро.",
 "Цягнік адпраўляецца з цэнтральнага вакзала а палове дзявятай раніцы.",
 "Галт тэрэг өглөөний найман хагаст төв буудлаас хөдөлнө.",
 "Қатора соати ҳаштюним субҳ аз истгоҳи марказӣ ҳаракат мекунад.",
 "Пойыз таңғы сегіз жарымда орталық вокзалдан жүреді.",
 "Поезд эртең менен сегиз жарымда борбордук вокзалдан кетет.",
 "火車早上八點半從中央車站出發。",
 "火车早上八点半从中央车站出发。",
 "今天天气很好，我们去公园散步吧。",
 "这本书我已经看完了，非常有意思。",
 "孩子们在院子里玩耍，笑声不断。",
 "请问最近的地铁站在哪里？",
 "这个手机的电量只剩下百分之十了。",
 "雨下得很大，记得带伞出门。",
 "会议记录已经发到你的邮箱了。",
 "列車は朝八時半に中央駅を出発します。",
 "今日はとても良い天気ですね。",
 "この店の料理は美味しくて、値段も安いです。",
 "一番近い駅はどこですか。",
 "会議の記録はもうメールで送りました。",
 "기차는 아침 여덟 시 반에 중앙역에서 출발합니다.",
 "아이들이 마당에서 놀고 있어서 웃음소리가 들립니다.",
 "회의 기록은 이미 메일로 보냈습니다.",
 "列車は朝八時半に中央駅を出発します。",
 "기차는 아침 여덟 시 반에 중앙역에서 출발합니다.",
 "รถไฟออกจากสถานีกลางเวลาแปดนาฬิกาครึ่งตอนเช้า.",
 "រថភ្លើងចេញពីស្ថានីយកណ្តាលនៅម៉ោងប្រាំបីកន្លះព្រឹក.",
 "ລົດໄຟອອກຈາກສະຖານີກາງເວລາແປດໂມງເຄິ່ງເຊົ້າ.",
 "ရထားသည် မနက် ရှစ်နာရီခွဲတွင် ဗဟိုဘူတာမှ ထွက်ခွာမည်။",
 "მატარებელი ცენტრალური სადგურიდან დილის რვა საათსა და ოცდაათ წუთზე გადის.",
 "Գնացքը մեկնում է կենտրոնական կայարանից առավոտյան ժամը ութն անց կես։",
 "הרכבת יוצאת מהתחנה המרכזית בשמונה וחצי בבוקר.",
 "Το τρένο αναχωρεί από τον κεντρικό σταθμό στις οκτώ και μισή το πρωί.",
 "ባቡሩ ጠዋት ስምንት ሰዓት ተኩል ከማዕከላዊው ጣቢያ ይነሳል።",
 "Ọkọ̀ ojú irin yóò gbéra ní wákàtí mẹ́jọ ààbọ̀ ní òwúrọ̀.",
 "Isitimela sizosuka esiteshini esimaphakathi ngesikhathi sika-8:30 ekuseni.",
 "Tareenku wuxuu ka baxaa saldhigga dhexe sideedda iyo badh subaxnimo.",
 "Hamaxostichus media octava hora matutina e statione centrali proficiscitur.",
 "Mae'r trên yn gadael yr orsaf ganolog am hanner awr wedi wyth y bore.",
 "Lestin fer frá aðalstöðinni klukkan hálf níu að morgni.",
 "Fágann an traein an stáisiún lárnach ag leathuair tar éis a hocht ar maidin.",
 "Il-ferrovija titlaq mill-istazzjon ċentrali fit-tmienja u nofs ta' filgħodu.",
 "Rong väljub keskjaamast pool üheksa hommikul.",
 "Vilciens atiet no centrālās stacijas astoņos trīsdesmit no rīta.",
 "Traukinys išvyksta iš centrinės stoties aštuntą trisdešimt ryto.",
 "Vlak odpelje z glavne postaje ob pol devetih zjutraj.",
 "Treni niset nga stacioni qendror në tetë e gjysmë të mëngjesit.",
 "Voz polazi sa glavne stanice u pola devet ujutro.",
 "Trena goizeko zortzi eta erdietan abiatzen da geltoki zentraletik.",
 "O tren sae da estación central ás oito e media da mañá.",
 "El tren surt de l'estació central a les vuit i mitja del matí.",
 "Den Zuch fiert um hallwer néng moies vum Zentralbahnhof fort.",
 "La trajno forveturos de la centra stacidomo je la oka kaj duono matene.",
 "Tren nan pati nan estasyon santral la a uit è edmi nan maten.",
 "Sitima imachoka ku siteshoni yapakati pa 8:30 m'mawa.",
 "Jirgin ƙasa zai tashi daga babban tashar da ƙarfe takwas da rabi na safe.",
 "Ụgbọ okporo ígwè ga-esi n'ọdụ ụgbọ elu pụọ n'elekere asatọ na ọkara nke ụtụtụ.",
 "Chitima chinosimuka pachiteshi chikuru na 8:30 mangwanani.",
 "Uloliwe uzosuka kwisikhululo esikhulu ngeyesibhozo nesiqingatha kusasa.",
 "Otly irden sagat sekiz ýarymda merkezi wokzaladan ugradyr.",
 "Poyezd ertalab sakkiz yarimda markaziy vokzaldan jo'naydi.",
 "Поезд иртәнге сигез ярымда үзәк вокзалдан китә.",
 "پويىز ئەتىگەن سەككىز يېرىم دە ئوتتۇرا بېكەتتىن ماڭىدۇ.",
 # short texts: labels, names, notifications, numbers, punctuation
 "Settings", "Battery 85 percent", "Wi-Fi", "Bluetooth on",
 "Rahul Sharma", "Priya", "Amit Patel", "Kavita ben", "Mom",
 "Doctor appointment", "Payment received", "₹1,250 paid to Amazon",
 "10:23", "3.14", "1,234,567", "100%", "OK", "Cancel", "Yes", "No",
 "New message from Rahul", "Missed call from +91 97272 73386",
 "Your OTP is 482913", "Charge complete", "Low battery",
 "Meeting at 4pm", "Call back later", "Delivered",
 "नमस्ते", "ધન્યવાદ", "谢谢", "こんにちは", "Bonjour", "Hola",
 "Danke schön", "Спасибо", "مرحبا", "ਸਤ ਸ੍ਰੀ ਅਕਾਲ", "নমস্কার",
 # mixed script, what a reader hits constantly
 "Meeting at 10:30 बजे with રાજ", "Hello नमस्ते world", "iPhone 15 Pro Max",
 "COVID-19 cases: 1,234", "Dr. Sharma said: wait; then go, quickly!",
 "...", "?!", "-", "(hello) [world] {x}", "Line one\nLine two", "Tab\there",
 "😀 Hello 👍", "https://example.com/a?b=c", "user@example.com",
 "The quick brown fox jumps over the lazy dog. 0123456789",
 "A" * 3 + " " + "very " * 40 + "long sentence without any stop",
]


if __name__ == "__main__":
    sys.exit(main(sys.argv))
