// English content (the reference language). Every other language has exactly the same keys and
// list lengths (the tests check this). Markup: **bold**, [label](page:id#fragment | https://...),
// {email} (support address as a link), {price}, {hours}, {appName}, {publisher}, {emailAddress}.
// Describe only what the apps ship (docs/PLAN.md, ADR 0001, ADR 0002, ADR 0005): the legal, support and account
// deletion pages cover the iPhone and the Android app; the home page stays iPhone-only until the public Android launch.

export default {
  meta: {
    price: 'US$3.99',
    dateLocale: 'en-GB',
  },

  common: {
    skipLink: 'Skip to main content',
    homeLabel: 'Telemote home page',
    nav: {
      label: 'Main',
      features: 'Features',
      how: 'How it works',
      pricing: 'Pricing',
      support: 'Support',
      getApp: 'Get the app',
      menu: 'Menu',
    },
    language: {
      label: 'Language',
      choose: 'Choose a language',
    },
    badges: {
      label: 'Download Telemote',
      appStore: 'Download on the App Store',
      googlePlay: 'Get it on Google Play',
      comingSoon: 'Coming soon',
    },
    stage: {
      label: 'Telemote on a phone, controlling a TV over Wi-Fi',
      tvName: 'Living Room',
      status: 'Connected',
      ok: 'OK',
      ch: 'CH',
    },
    pageNames: {
      home: 'Home',
      support: 'Support',
      privacy: 'Privacy Policy',
      terms: 'Terms of Use',
      deleteAccount: 'Delete your account',
    },
    footer: {
      tagline: 'The universal TV remote for iPhone.',
      product: 'Product',
      help: 'Help',
      legal: 'Legal',
      languages: 'Languages',
      faq: 'FAQ',
      contact: 'Contact support',
      disclaimer:
        'Telemote is not affiliated with or endorsed by Samsung, LG, Roku, Google, Amazon, Sony, Vizio, Philips, Panasonic or Hisense. All trademarks belong to their owners.',
      apple:
        'Apple and the Apple logo are trademarks of Apple Inc., registered in the U.S. and other countries. App Store is a service mark of Apple Inc.',
      google: 'Google Play and the Google Play logo are trademarks of Google LLC.',
      copyright: '© {year} {publisher}. All rights reserved.',
    },
    legal: {
      effective: 'Effective {date}',
      translationNotice:
        'This page is available in several languages for your convenience. If a translation differs from the English version, the English version prevails.',
      englishVersion: 'Read the English version',
      onThisPage: 'On this page',
      questions: 'Questions? Write to {email}.',
      backToTop: 'Back to top',
    },
  },

  pages: {
    home: {
      title: 'Telemote: Universal TV Remote for iPhone',
      description:
        'Turn your iPhone into a fast, beautiful remote for Samsung, LG, Roku, Android TV and Google TV. Works over your Wi-Fi. {hours} hours free, then {price} a year.',
      hero: {
        eyebrow: 'Universal TV remote for iPhone',
        title: 'Your TV, in your hand.',
        lead:
          'Telemote turns your iPhone into a fast, beautiful remote for your smart TV. It finds your TV on your Wi-Fi, pairs in a few taps and puts every button you need under your thumb.',
        note: 'Free for {hours} hours after you sign in, then {price} per year.',
        secondary: 'See how it works',
      },
      brands: {
        title: 'Works with the TVs you already have',
        list: ['Samsung', 'LG', 'Roku', 'Android TV', 'Google TV'],
        note:
          'Samsung smart TVs from 2016 on, LG webOS TVs, Roku TVs and streaming players, and TVs and streaming devices with Android TV or Google TV.',
      },
      how: {
        title: 'How it works',
        intro:
          'No extra hardware, nothing to install on the TV. Your iPhone and your TV just need to be on the same Wi-Fi.',
        steps: [
          {
            title: 'Join the same Wi-Fi',
            body:
              'Connect your iPhone to the network your TV uses. Telemote asks for local network access so it can see your TV.',
          },
          {
            title: 'Find your TV',
            body: 'TVs on your network appear on their own. You can also enter your TV’s IP address.',
          },
          {
            title: 'Pair once',
            body:
              'Allow the connection on the TV, or type the code it shows. Telemote guides you through the steps for your brand.',
          },
          {
            title: 'Take control',
            body:
              'Navigate, change the volume and channels, control playback and more. Commands go straight to your TV.',
          },
        ],
      },
      features: {
        title: 'Everything a remote should do',
        intro: 'Designed for one hand and built for speed, with the buttons you reach for every day.',
        items: [
          {
            title: 'The full remote',
            body:
              'D-pad and OK, Back, Home and Menu, volume and mute, channels, power, playback controls and a number pad.',
          },
          {
            title: 'Only buttons that work',
            body: 'Telemote shows only the controls your TV supports, so every button you see does something.',
          },
          {
            title: 'Finds your TV',
            body: 'TVs on your Wi-Fi network show up on their own, ready to connect. Or enter an IP address.',
          },
          {
            title: 'Guided pairing',
            body:
              'Clear steps for every brand: allow the phone on Samsung, accept on LG, type a code on Android TV and Google TV, change one setting on Roku.',
          },
          {
            title: 'Feels like a real remote',
            body:
              'Every press gives a crisp haptic tap and a visual response. If a command fails, you know right away.',
          },
          {
            title: 'Try it without a TV',
            body: 'The Demo TV reacts to every button, so you can explore Telemote before you connect your own TV.',
          },
          {
            title: 'Help built in',
            body:
              'A troubleshooting guide checks the usual suspects for your brand, such as Wi-Fi, VPN and TV settings.',
          },
          {
            title: 'All your TVs',
            body: 'Save the TVs in your home and switch between them from the TV menu.',
          },
          {
            title: 'Turn the TV on',
            body: 'Wake TVs that allow it over the network, straight from your iPhone.',
          },
          {
            title: 'Speaks your language',
            body: 'English, French, Spanish, Turkish and Arabic, in light or dark mode.',
          },
        ],
      },
      privacy: {
        title: 'Private by design',
        intro: 'Telemote is a remote, not a data business.',
        points: [
          {
            title: 'No ads, no tracking',
            body: 'No advertising, no advertising identifiers and no tracking across apps or websites.',
          },
          {
            title: 'Your account is just an email',
            body: 'Sign in with a one-time code sent to your email address. No password, no profile.',
          },
          {
            title: 'Commands stay at home',
            body:
              'Your iPhone talks to your TV directly over your home network. Commands never pass through our servers.',
          },
          {
            title: 'TV details stay on your iPhone',
            body: 'TV names, addresses and pairing keys are stored only on your device, the keys in the iOS Keychain.',
          },
          {
            title: 'Delete it any time',
            body: 'Delete your account in the app and its data is removed from our servers right away, and from our backups within three months.',
          },
        ],
        link: 'Read the privacy policy',
      },
      pricing: {
        title: 'One simple price',
        intro: 'Every feature included. No ads, no tiers, no surprises.',
        plan: 'Telemote annual subscription',
        free: '{hours} hours free',
        freeDetail: 'Your free time starts when you first sign in.',
        price: '{price}',
        per: 'per year',
        priceNote: 'Prices vary by country and the app shows yours before you buy.',
        points: [
          'Every feature and every update included',
          'Renews every year until you cancel',
          'Cancel any time in your App Store subscription settings',
          'Nothing is charged when the free hours end: you subscribe only if you choose to',
        ],
      },
      faq: {
        title: 'Questions and answers',
        items: [
          {
            q: 'Which TVs does Telemote work with?',
            a:
              'Samsung smart TVs from 2016 on (Tizen), LG smart TVs with webOS, Roku TVs and Roku streaming players, and TVs and streaming devices with Android TV or Google TV. Your iPhone and your TV need to be on the same Wi-Fi network.',
          },
          {
            q: 'Do I need an account?',
            a:
              'Yes. You sign in with your email address and a 6-digit code that we email to you, with no password. Your account holds your free hours and your subscription, and you can delete it in the app at any time.',
          },
          {
            q: 'How do the free hours work?',
            a:
              'The first {hours} hours after your first sign-in are free, with every feature. After that, Telemote needs the annual subscription. Nothing is charged automatically when the free hours end.',
          },
          {
            q: 'How much does Telemote cost?',
            a:
              '{price} per year in the United States. Prices in other countries are set by the App Store and shown in the app before you buy. The subscription renews every year until you cancel it.',
          },
          {
            q: 'How do I cancel?',
            a:
              'On your iPhone, open Settings, tap your name, then Subscriptions, choose Telemote and cancel. Cancel at least 24 hours before the renewal date to avoid the next charge. You keep access until the end of the year you paid for.',
          },
          {
            q: 'Does Telemote need the internet?',
            a:
              'Signing in needs an internet connection. Controlling your TV only needs your home Wi-Fi: commands go straight from your iPhone to the TV.',
          },
          {
            q: 'Which iPhones are supported?',
            a: 'Telemote runs on iPhone with iOS {minimumOS} or later.',
          },
          {
            q: 'What data does Telemote collect?',
            a:
              'Very little: your email address for your account, the status of your subscription and, if Apple Ads measurement is on, whether an Apple Ads ad led to your install. If you agree, the app also sends us usage and diagnostic data that isn’t linked to your account. There are no ads and no tracking, and your TV details stay on your iPhone. The [privacy policy](page:privacy) has the details.',
          },
          {
            q: 'Is Telemote made by a TV brand?',
            a:
              'No. Telemote is an independent app. It is not affiliated with or endorsed by Samsung, LG, Roku, Google or any other TV maker.',
          },
        ],
        more: 'More answers in [Support](page:support).',
      },
      download: {
        title: 'Get Telemote',
        body: 'The universal TV remote for iPhone. Free for {hours} hours after you sign in.',
      },
    },

    support: {
      title: 'Help and Support · Telemote',
      description:
        'Get help with Telemote: local network access, pairing Samsung, LG, Roku and Android TV, turning your TV on, your subscription and your account.',
      h1: 'How can we help?',
      intro: 'Answers to the most common questions about Telemote. Still stuck? Write to us.',
      contact: {
        title: 'Contact support',
        body: 'Email {email} and we’ll get back to you.',
        tips:
          'Tell us your phone model, your TV brand and model, and what you see on the screen. It helps us find the answer faster.',
      },
      sectionsLabel: 'Topics',
      sections: [
        {
          id: 'getting-started',
          title: 'Getting started',
          items: [
            {
              q: 'Why does Telemote ask for local network access?',
              a:
                'To find your TV and send it commands, Telemote talks to devices on your Wi-Fi network. On iPhone and on Android 17 and later, you’re asked to allow this the first time. It’s used only for the TVs in your home, and your network details never leave your phone.',
            },
            {
              q: 'I didn’t allow local network access. How do I turn it on?',
              a: [
                'The steps depend on your phone:',
                {
                  list: [
                    '**iPhone:** open the Settings app, go to Privacy & Security > Local Network and turn on Telemote. If Local Network is already on, turn it off and on again. If that doesn’t help, restart this device.',
                    '**Android 17 and later:** open the Settings app, go to Apps > Telemote > Permissions > Nearby devices and choose Allow.',
                    '**Android 16 and earlier:** Telemote needs no permission to reach your local network, so there’s nothing to turn on.',
                  ],
                },
                'In Telemote, the troubleshooting screen also has a button that opens Telemote’s page in Settings.',
              ],
            },
            {
              q: 'My TV doesn’t appear in the list.',
              a: [
                'Check these, then look again:',
                {
                  list: [
                    'The TV is on, or set to stay connected in standby.',
                    'Your phone and the TV are on the same network. Guest networks and separate 2.4 GHz and 5 GHz networks can keep them apart.',
                    'On iPhone and iPad, Local Network is on for Telemote. If it’s off or doesn’t seem to work, follow the iPhone steps under “I didn’t allow local network access” above.',
                    'A VPN is off, or allows local network access.',
                    'Your router doesn’t isolate devices from each other (AP or client isolation), which is common on guest networks.',
                  ],
                },
                'A TV can be on and still stop responding to other devices on the network. Restarting it usually fixes this: on a **Samsung** TV, with the TV on, hold the power button on its own remote until the screen turns off and comes back on; for **other brands**, turn the TV off, unplug it for one minute, plug it back in and turn it on. After the restart, wait up to two minutes, then look again.',
                'If the TV is on but still isn’t listed, tap Enter IP Address in Telemote and type the TV’s IP address. The TV shows it in its network settings.',
              ],
            },
            {
              q: 'Where do I find my TV’s IP address?',
              a: [
                'In the TV’s network settings:',
                {
                  list: [
                    '**Samsung:** Settings > General > Network > Network Status > IP Settings. On 2022 and newer models: Settings > All Settings > Connection > Network > Network Status > IP Settings.',
                    '**LG:** All Settings > General > Network, then Wi-Fi Connection or Wired Connection. On older models, Network is directly under All Settings.',
                    '**Roku:** Settings > Network > About.',
                    '**Android TV and Google TV:** Settings > Network & Internet, then your network. On some models: Settings > Device Preferences > About > Status.',
                  ],
                },
              ],
            },
          ],
        },
        {
          id: 'pairing',
          title: 'Pairing your TV',
          items: [
            {
              q: 'Samsung',
              a: [
                'The first time you connect, your TV asks whether to allow this phone. Select **Allow** with the TV remote.',
                'If the phone was denied, open Settings > General > External Device Manager > Device Connection Manager > Device List on the TV, then allow or delete the phone and try again. On newer models, External Device Manager is under Settings > All Settings > Connection.',
              ],
            },
            {
              q: 'LG',
              a: [
                'A request from your phone appears on the TV. Select **Accept** with the TV remote.',
                'On older models, turn on LG Connect Apps in Settings > Network first. If you declined the request, try again and choose Accept.',
              ],
            },
            {
              q: 'Roku',
              a: [
                'Roku TVs and players must allow control from phone apps:',
                {
                  steps: [
                    'Press Home on the Roku remote.',
                    'Go to Settings > System > Advanced system settings > Control by mobile apps.',
                    'Choose Enabled. On some models, open Network access first.',
                  ],
                },
                'If you don’t see Control by mobile apps, go to Settings > System > Advanced system settings > External Control > Network access and choose Default. Choose Permissive only if Default doesn’t work: it also lets devices outside your home network control the TV.',
              ],
            },
            {
              q: 'Android TV and Google TV',
              a: [
                'Your TV shows a code. Type it in Telemote to pair.',
                'If pairing fails, make sure Android TV Remote Service is turned on and up to date: Settings > Apps > See all apps > Show system apps. If the TV keeps asking to pair, open Android TV Remote Service there, choose Clear storage, then pair again.',
              ],
            },
            {
              q: 'My TV was reset or updated and stopped responding.',
              a:
                'Pair it again from the TV menu in Telemote. You’ll accept on the TV or type a new code.',
            },
          ],
        },
        {
          id: 'power',
          title: 'Turning the TV on',
          items: [
            {
              q: 'Can Telemote turn my TV on?',
              a: [
                'Yes, if the TV allows it. Most TVs need a setting to stay reachable in standby:',
                {
                  list: [
                    '**Samsung:** turn on Power On with Mobile in Settings > General > Network > Expert Settings (2022 and newer: Settings > All Settings > Connection > Network > Expert Settings).',
                    '**LG:** turn on Turn on via Wi-Fi in All Settings > General > Devices > External Devices > TV On With Mobile (older models: Settings > General > Mobile TV On).',
                    '**Roku TV:** Fast TV Start in Settings > System > Power can keep the TV reachable. Streaming players stay on.',
                    '**Android TV and Google TV:** turn on Remote start in Settings > Network & Internet. Some makers call it Network standby.',
                  ],
                },
              ],
            },
          ],
        },
        {
          id: 'subscription',
          title: 'Subscription and billing',
          items: [
            {
              q: 'What happens when my free hours end?',
              a:
                'Your free time lasts {hours} hours from your first sign-in and is given once per email address. When it ends, Telemote asks you to subscribe to keep using the remote, and nothing is charged automatically. You can still sign out, delete your account and read the legal pages.',
            },
            {
              q: 'How do I subscribe?',
              a:
                'In Telemote, open Settings and tap Subscribe, or subscribe on the screen that appears when your free hours end. Apple (on iPhone) or Google Play (on Android) handles the payment.',
            },
            {
              q: 'How do I restore my subscription on a new phone?',
              a:
                'Sign in with the same email address, then tap Restore Purchases on the subscription screen or in Settings. Use the Apple Account (on iPhone) or the Google account (on Android) you subscribed with.',
            },
            {
              q: 'How do I cancel or manage my subscription?',
              a: [
                'In Telemote, open Settings and tap Manage Subscription. You can also cancel in the store you subscribed in:',
                {
                  list: [
                    '**iPhone:** open Settings, tap your name, then Subscriptions, and choose Telemote. Cancel at least 24 hours before the renewal date to avoid the next charge.',
                    '**Android:** open the Play Store app, tap your profile icon, then Payments & subscriptions > Subscriptions, and choose Telemote, or go to [play.google.com/store/account/subscriptions](https://play.google.com/store/account/subscriptions). Cancel before the renewal date to avoid the next charge.',
                  ],
                },
                'You keep access until the end of the year you paid for.',
              ],
            },
            {
              q: 'How do I get a refund?',
              a:
                'On iPhone, Apple handles all payments, so refunds are requested from Apple at [reportaproblem.apple.com](https://reportaproblem.apple.com); we can’t issue App Store refunds ourselves. On Android, refunds follow [Google Play’s refund policies](https://support.google.com/googleplay/answer/2479637), which explain how to request one.',
            },
            {
              q: 'Does deleting my account cancel my subscription?',
              a:
                'No. The subscription is billed by Apple or Google Play, so cancel it in your Apple Account’s or Google Play account’s subscription settings as described above.',
            },
          ],
        },
        {
          id: 'account',
          title: 'Your account',
          items: [
            {
              q: 'I didn’t get the sign-in code.',
              a:
                'Codes come from login@telemote.help and stay valid for 10 minutes. Check your spam or junk folder and make sure you typed your address correctly. You can ask for a new code after 60 seconds.',
            },
            {
              q: 'How do I sign out?',
              a: 'In Telemote, open Settings and tap Sign Out. To sign in again, you’ll need a new code from your email.',
            },
            {
              q: 'How do I delete my account?',
              a:
                'In Telemote, open Settings and tap Delete Account. No longer have the app? Delete it on the [account deletion page](page:deleteAccount) with a code that we email you.',
            },
          ],
        },
      ],
    },

    privacy: {
      title: 'Privacy Policy · Telemote',
      description:
        'How Telemote handles your data: an email-only account, no ads or tracking, TV details kept on your device, and your rights under the GDPR.',
      h1: 'Privacy Policy',
      intro:
        'Telemote is a TV remote for iPhone and Android. We collect as little as we can: an email address to sign you in and the status of your subscription. This policy explains what we process, why, and the choices you have.',
      sections: [
        {
          id: 'who-we-are',
          title: 'Who we are',
          blocks: [
            'Telemote is published by {publisher}, an individual developer based in Ireland (“we”, “us”). We are the controller of the personal data described in this policy.',
            'Contact: {email}.',
          ],
        },
        {
          id: 'summary',
          title: 'In short',
          blocks: [
            {
              list: [
                'Your account is just your email address. We use it to sign you in with one-time codes.',
                'No ads, no tracking, no advertising identifiers, no selling of data.',
                'Your TV names, addresses and pairing keys stay on your device.',
                'Commands go directly from your phone to your TV over your home network, never through our servers.',
                'You can delete your account at any time, in the app or on our website.',
              ],
            },
          ],
        },
        {
          id: 'data-we-process',
          title: 'What we process and why',
          blocks: [
            { h3: 'Your account' },
            'When you sign in, you give us your email address and we email you a 6-digit code. We store your email address, when your account was created, when you first and last signed in, when your free hours end, and the language of your sign-in emails.',
            '**Why:** to create your account, sign you in, keep it secure and give you your free hours. **Legal basis:** performance of our contract with you (Article 6(1)(b) GDPR).',
            { h3: 'After you delete your account' },
            'When you delete your account, we keep one record for 12 months: a keyed, one-way hash of your email address and the time your free hours end or ended. It holds no email address, account ID, IP address or data about your devices or TVs, can’t be turned back into your email address and isn’t linked to any other data. If you sign up again with the same address, your free hours don’t start over: the new account keeps the old end time.',
            '**Why:** so that deleting your account and signing up again with the same email address doesn’t give new free hours. **Legal basis:** our legitimate interest in preventing abuse of the free hours (Article 6(1)(f) GDPR). **How long:** 12 months after the deletion; then the record is deleted automatically. Questions about it? Write to {email}.',
            { h3: 'Sign-in codes and sessions' },
            'Sign-in codes are never stored in readable form, only as a keyed hash. A code is valid for 10 minutes, and code records are deleted after 24 hours. They also hold keyed hashes of your email address and of the IP address that asked for the code, which we use to limit abuse. Codes that confirm an account deletion on our website are handled the same way.',
            'When you are signed in, the app keeps a session token on your device: on iPhone in the iOS Keychain, on Android encrypted with a key held in the Android Keystore. Our server stores a hash of it, the platform, version and build of the app that signed in, and when the session started and was last used.',
            '**Why:** to keep you signed in securely and to stop misuse. **Legal basis:** our contract with you, and our legitimate interest in protecting the service (Article 6(1)(f) GDPR).',
            { h3: 'Your subscription' },
            'On iPhone, you buy the subscription from Apple through the App Store; on Android, from Google through Google Play’s billing system. Apple or Google processes the payment; we never see your payment details. RevenueCat, our subscription service provider, receives your purchase and subscription records from Apple or Google, together with basic technical information about the app and your device, and links them to a random account ID, not to your email address. Our server keeps a copy of your subscription status (active or not, until when, whether it renews) and a record of the subscription events it processed.',
            '**Why:** to give you access while your subscription is active. **Legal basis:** our contract with you.',
            { h3: 'Connection data' },
            'When the app talks to our server, your IP address and request details are processed to deliver the response and to protect the service, for example with rate limits. Our own logs never contain your email address, codes, tokens or IP address. Our hosting provider keeps standard request logs, which include IP addresses, for a limited time.',
            '**Legal basis:** our legitimate interest in running and protecting the service.',
            { h3: 'Emails to support' },
            'If you write to {emailAddress}, we use your email address and your message to answer you, and keep them only as long as we need to help you and to keep a record of your request.',
            '**Legal basis:** our legitimate interest in answering you, or our contract with you when your message is about your account or subscription.',
            { h3: 'Apple Ads install measurement' },
            'This applies only to the iPhone app. When Apple Ads measurement is on, the app gets a token from Apple’s AdServices framework, and RevenueCat sends it to Apple. Apple answers whether you installed Telemote from an Apple Ads ad and, if so, gives details of that ad, such as the IDs of its campaign, ad group and keyword. RevenueCat keeps the answer with your purchase records, under your random account ID. The Android app doesn’t measure ads at all. Telemote doesn’t use your device’s advertising identifier (the IDFA on iPhone, the advertising ID on Android), doesn’t track you across other apps or websites and shows no ads.',
            '**Why:** to see whether our ads in the App Store work. **Legal basis:** in the European Economic Area, the United Kingdom and Switzerland, your consent (Article 6(1)(a) GDPR); elsewhere, our legitimate interest in measuring our own marketing (Article 6(1)(f) GDPR).',
            '**Your choice:** if your App Store country is in the European Economic Area, the United Kingdom or Switzerland, or the app can’t tell the country, the app asks once for your consent and measures nothing without it. Elsewhere, it is on unless you turn it off. To change your choice at any time, open Settings in Telemote and turn **Apple Ads Measurement** on or off in the Privacy section. Turning it off stops it from then on; a token that was already sent can’t be taken back.',
            { h3: 'Usage and diagnostics' },
            'The app asks you once, while you set it up, whether you want to share usage and diagnostics with us. It asks in every country, and sharing stays off until you agree: before you answer, and if you say no, the app records and sends no usage or diagnostic data. If you agree, it sends the following to our server:',
            {
              list: [
                '**Usage events:** short records of what happens in the app, such as a successful or failed TV pairing (with the TV brand and how long it took or the type of error), a failed command, the subscription screen being shown or a completed purchase. They also contain technical details such as the app version, the iOS or Android version and the app’s language.',
                '**Diagnostic reports:** reports on the app’s crashes, hangs and performance (on iPhone, iOS prepares them for the app through MetricKit). They contain technical details such as the app version, the iOS or Android version, the device model and where in the app’s code a problem occurred. Before sending a report, the app removes the text of any error messages from it.',
              ],
            },
            'This data never contains your email address, IP or MAC addresses, Wi-Fi network names, device names, or the names, models or identifiers of your TVs. Our server stores it without your account ID, IP address or any device identifier, so it isn’t linked to you.',
            '**Why:** to find and fix crashes and to make pairing and connections more reliable. **Legal basis:** your consent (Article 6(1)(a) GDPR). **How long:** usage events are deleted automatically 12 months after they reach us, diagnostic reports after 90 days.',
            '**Your choice:** to change your answer at any time, open Settings in Telemote and turn **Share Usage and Diagnostics** on or off in the Privacy section. Turning sharing off stops it from then on and deletes the usage events still waiting on your device. Data that has already reached us isn’t linked to you, so we can’t find yours to give you a copy or delete it; it is deleted on the schedule above. This choice is separate from Apple Ads measurement.',
            'Apart from the Apple Ads install measurement above, Telemote contains no advertising or third-party analytics software: usage events and diagnostic reports go only to our own server. Separately, if you turn on sharing with app developers in your iPhone’s settings, Apple may share crash reports and usage statistics with us under Apple’s own privacy policy. Likewise, if you let your Android device share usage and diagnostics data with Google, Google may share crash reports and performance statistics about the app with us through Google Play, under Google’s own privacy policy.',
          ],
        },
        {
          id: 'on-your-device',
          title: 'What stays on your device',
          blocks: [
            'The TVs you save, with their names, network addresses and hardware addresses, and the keys, tokens and certificates used to pair with them, are stored only on your device and are never sent to us. On iPhone, pairing secrets are kept in the iOS Keychain. On Android, they are encrypted with a key held in the Android Keystore, and the app turns off backups of its data, so none of it ends up in Google backups.',
            'On iPhone, Telemote uses the local network permission only to find and control the TVs in your home. On Android, it uses internet and network access, with Wi-Fi multicast to discover TVs; on Android 17 and later, it also asks for local network access (called Nearby devices in Android’s settings), which it uses only to find and control your TVs and never to determine your location. Commands go directly from your phone to your TV; your Wi-Fi network name and other network details are never sent to us. Your TV and its maker’s services handle data under the TV maker’s own privacy policy.',
          ],
        },
        {
          id: 'what-we-dont-do',
          title: 'What we don’t do',
          blocks: [
            {
              list: [
                'We show no ads and use no advertising identifiers, so the app never asks to track you.',
                'We don’t sell or rent your data, or share it for advertising.',
                'We don’t build profiles of you or make automated decisions that have legal or similarly significant effects on you.',
              ],
            },
          ],
        },
        {
          id: 'providers',
          title: 'Service providers',
          blocks: [
            'These providers process personal data for us under data processing terms, only to provide their service:',
            {
              table: {
                head: ['Provider', 'What it does', 'Data', 'Where'],
                rows: [
                  ['Railway', 'Hosts our server, database and this website', 'Account, session and subscription data; usage events and diagnostic reports; request logs', 'United States (US West)'],
                  ['Resend', 'Sends the emails with your sign-in and deletion codes, and receives emails to support', 'Email address, the emails with your codes, emails to support and delivery records', 'European Union (Ireland)'],
                  ['RevenueCat', 'Manages subscription status and, on iPhone, measures Apple Ads installs', 'Random account ID, purchase records, basic app and device information and, on iPhone, the Apple Ads token and install details', 'United States'],
                ],
              },
            },
            'Apple sells the subscription in the App Store, processes your payment and runs Apple Ads; Google sells the subscription in Google Play and processes your payment. Each acts as an independent controller under its own privacy policy.',
          ],
        },
        {
          id: 'transfers',
          title: 'International transfers',
          blocks: [
            'Our server and database run in the United States, and some of our providers are based there. When personal data leaves the European Economic Area, we rely on the safeguards the GDPR provides, such as the European Commission’s Standard Contractual Clauses in our providers’ data processing terms, or an adequacy decision where one applies. You can ask us for more information.',
          ],
        },
        {
          id: 'retention',
          title: 'How long we keep data',
          blocks: [
            {
              list: [
                '**Account data:** until you delete your account.',
                '**Record kept after an account deletion:** 12 months after the deletion, then deleted automatically.',
                '**Sign-in and deletion codes:** valid for 10 minutes; records are deleted after 24 hours.',
                '**Sessions:** a session expires after 90 days without use; expired tokens are deleted, and records of ended sessions after 30 days.',
                '**Subscription status:** until you delete your account. Records of processed subscription events are kept for 180 days and lose their link to you when you delete your account.',
                '**Usage events and diagnostic reports:** usage events are deleted automatically 12 months after they reach us, diagnostic reports after 90 days.',
                '**Backups:** our database is backed up automatically. Deleted data can remain in backups until they expire, at most three months later.',
              ],
            },
            'RevenueCat keeps purchase records and Apple Ads install details under your random account ID. When you delete your account, we have RevenueCat delete them too.',
          ],
        },
        {
          id: 'your-rights',
          title: 'Your rights',
          blocks: [
            'Under the GDPR you can ask us for access to your data, correction, deletion, restriction of processing and a copy in a portable format, and you can object to processing based on our legitimate interests. Where we rely on your consent, you can withdraw it at any time.',
            'You can delete your account yourself at any time, in the app or on our [account deletion page](page:deleteAccount). For your other rights, write to {email} from the email address of your account. We answer within one month and may ask you to confirm that the address is yours.',
            'You can also complain to the Data Protection Commission in Ireland ([dataprotection.ie](https://www.dataprotection.ie)) or to the data protection authority where you live.',
          ],
        },
        {
          id: 'security',
          title: 'Security',
          blocks: [
            'Connections between the app and our server are encrypted. Sign-in codes and session tokens are stored on our server only as hashes. On your device, your session and TV pairing secrets are kept in the iOS Keychain on iPhone and, on Android, encrypted with a key held in the Android Keystore. No system is perfectly secure, but we work to protect your data and to fix problems quickly.',
          ],
        },
        {
          id: 'children',
          title: 'Children',
          blocks: [
            'Telemote is not intended for children under 13. If you believe a child has given us their email address, write to us and we will delete the account.',
          ],
        },
        {
          id: 'website',
          title: 'This website',
          blocks: [
            'www.telemote.help uses no cookies, no analytics and no tracking, and loads nothing from other websites. Our hosting provider processes your IP address and request details to deliver the pages and protect the site, and may keep standard server logs for a limited time. The account deletion page sends the email address and code that you enter to our server, only to delete your account.',
          ],
        },
        {
          id: 'changes',
          title: 'Changes to this policy',
          blocks: [
            'We will publish any change on this page with a new effective date. If a change matters to you, we will also tell you in the app before it takes effect.',
          ],
        },
      ],
    },

    terms: {
      title: 'Terms of Use · Telemote',
      description:
        'The terms for using Telemote: your license and account, the free hours and the annual subscription, third-party TVs, and your rights as a consumer.',
      h1: 'Terms of Use',
      intro:
        'These terms apply to the Telemote app, this website and the services behind them, provided by {publisher}, Ireland (“we”, “us”). By using Telemote you agree to them.',
      sections: [
        {
          id: 'agreement',
          title: 'The agreement',
          blocks: [
            'If you download Telemote from the App Store, Apple’s [Licensed Application End User License Agreement](https://www.apple.com/legal/internet-services/itunes/dev/stdeula/) (the Standard EULA) also applies to your use of the app. These terms add to it. If they conflict with the Standard EULA about the app, the Standard EULA prevails. If you download Telemote from Google Play, the Standard EULA doesn’t apply, and the [Google Play Terms of Service](https://play.google.com/about/play-terms/) govern your use of Google Play, including buying the subscription.',
          ],
        },
        {
          id: 'license',
          title: 'Your license and acceptable use',
          blocks: [
            'We give you a personal, non-exclusive, non-transferable license to use Telemote on Apple or Android devices you own or control, as the usage rules of the App Store or Google Play allow. You may not:',
            {
              list: [
                'control TVs or devices that you are not allowed to control;',
                'misuse our servers, for example by sending automated or excessive requests, creating accounts in bulk or trying to get around the free hours;',
                'copy, modify or reverse engineer the app, except where the law allows it;',
                'use Telemote in breach of any law.',
              ],
            },
          ],
        },
        {
          id: 'account',
          title: 'Your account',
          blocks: [
            'You sign in with an email address that you control and a one-time code. Keep access to your email secure: anyone who can read your codes can sign in to your account. You must be old enough to accept these terms where you live, or have the permission of a parent or guardian.',
            'You can delete your account at any time in the app, under Settings > Delete Account, or on our [account deletion page](page:deleteAccount).',
          ],
        },
        {
          id: 'subscription',
          title: 'Free hours and subscription',
          blocks: [
            {
              list: [
                '**Free hours:** the first {hours} hours after your first sign-in are free, with every feature, once per email address: if you delete your account and sign up again with the same address, the free hours don’t start over. This is not a free trial of the App Store or Google Play, and nothing is charged when it ends.',
                '**Subscription:** after the free hours, Telemote requires an auto-renewable subscription bought through the App Store on iPhone or through Google Play on Android. It lasts one year and costs {price} per year in the United States. Prices in other countries are set by the App Store or Google Play; the price in your country, including any taxes, is shown in the app before you buy.',
                '**Payment and renewal:** payment is charged to your Apple Account or Google Play account when you confirm the purchase. The subscription renews automatically every year until you cancel it. In the App Store, cancel at least 24 hours before the end of the current period, because the renewal is charged within the 24 hours before the period ends; in Google Play, cancel before the renewal date.',
                '**Cancellation:** cancel in your Apple Account’s or Google Play account’s subscription settings, or from Manage Subscription in the app. On iPhone: Settings > your name > Subscriptions. On Android: Play Store app > profile icon > Payments & subscriptions > Subscriptions, or [play.google.com/store/account/subscriptions](https://play.google.com/store/account/subscriptions). You keep access until the end of the period you paid for.',
                '**Refunds:** for the App Store, Apple handles payments and refund requests under its own terms, at [reportaproblem.apple.com](https://reportaproblem.apple.com). For Google Play, refunds follow [Google Play’s refund policies](https://support.google.com/googleplay/answer/2479637). This does not affect any statutory rights you have, such as the right of withdrawal in the EU where it applies.',
                '**Price changes:** if the price changes, Apple or Google informs you and, where the law requires it, asks for your agreement before the next renewal.',
              ],
            },
          ],
        },
        {
          id: 'third-party-tvs',
          title: 'Third-party TVs and trademarks',
          blocks: [
            'Telemote works with TVs and streaming devices made by other companies, through the interfaces they offer on your local network. We don’t control these devices: a maker can change or switch off an interface in a software update, and some models or features may not work. The [Support](page:support) page lists what we support.',
            'Telemote is not affiliated with or endorsed by Samsung, LG, Roku, Google, Amazon, Sony, Vizio, Philips, Panasonic or Hisense. All trademarks belong to their owners and are used only to describe compatibility.',
          ],
        },
        {
          id: 'availability',
          title: 'Availability and changes',
          blocks: [
            'We work to keep Telemote reliable, but we can’t promise that it will always be available or free of errors. Signing in needs an internet connection. We may improve, change or remove features, and we will keep the app’s core purpose, controlling your TV, for as long as we offer the subscription.',
          ],
        },
        {
          id: 'warranty',
          title: 'Warranty',
          blocks: [
            'To the extent the law allows, Telemote is provided “as is”, without warranties beyond those that the law gives you. If you are a consumer in the European Union, you have a legal guarantee that digital content and services conform to the contract, and these terms do not limit it.',
          ],
        },
        {
          id: 'liability',
          title: 'Liability',
          blocks: [
            'To the extent the law allows, we are not liable for indirect or consequential loss, or for loss of data or profits, and our total liability to you is limited to the amount you paid for Telemote in the 12 months before the claim.',
            'Nothing in these terms limits liability for death or personal injury caused by negligence, for fraud, for gross negligence or intentional misconduct, or any other liability that cannot be limited by law, and nothing affects the mandatory rights you have as a consumer.',
          ],
        },
        {
          id: 'termination',
          title: 'Ending the agreement',
          blocks: [
            'You can stop using Telemote and delete your account at any time. We may suspend or close an account that seriously or repeatedly breaks these terms, and will tell you why where we can. Deleting an account does not cancel a subscription billed by Apple or Google Play: cancel it in your Apple Account settings or in Google Play.',
          ],
        },
        {
          id: 'law',
          title: 'Governing law',
          blocks: [
            'These terms are governed by the law of Ireland. If you are a consumer, you also keep the protection of the mandatory laws of the country where you live, and you can bring a claim in the courts of that country or in Ireland.',
          ],
        },
        {
          id: 'changes',
          title: 'Changes to these terms',
          blocks: [
            'We may update these terms, for example when we add features or when the law changes. We will publish the new version on this page with a new effective date and, if a change matters to you, tell you in the app before it takes effect.',
          ],
        },
        {
          id: 'contact',
          title: 'Contact',
          blocks: ['Questions about these terms? Write to {email}.'],
        },
      ],
    },

    deleteAccount: {
      title: 'Delete Your Account · Telemote',
      description:
        'Delete your Telemote account in the app, or on this page with a code that we email you. What is deleted, what is not, and how to cancel your subscription.',
      h1: 'Delete your account',
      intro: 'You can delete your Telemote account at any time: in the app, or on this page with a code that we email you.',
      sections: [
        {
          id: 'in-the-app',
          title: 'Delete it in the app',
          blocks: [
            {
              steps: [
                'Open Telemote and tap the Settings button (the gear) at the top of the remote.',
                'In the Account section, tap **Delete Account**.',
                'Confirm that you want to delete your account.',
              ],
            },
            'If your free hours have ended and the subscription screen is showing, you can tap Delete Account there too.',
          ],
        },
        {
          id: 'on-this-page',
          title: 'Delete it on this page',
          blocks: [
            'No longer have the app? Enter the email address of your account. If an account exists for it, we email you a 6-digit code that confirms the deletion.',
            { form: 'deletion' },
          ],
        },
        {
          id: 'what-is-deleted',
          title: 'What is deleted',
          blocks: [
            {
              list: [
                'Your account, your email address, your sessions and your subscription status on our servers, immediately. An app that is still signed in signs out the next time it connects.',
                'Pending sign-in and deletion codes for your address.',
                'Your purchase records at RevenueCat, which handles purchases for us.',
                'When you delete in the app: the TVs saved on that device, with their pairing keys. After deleting on this page, delete the app to remove them.',
              ],
            },
            'So that deleting your account doesn’t give new free hours, we keep a keyed, one-way hash of your email address and the end of your free hours for 12 months, linked to nothing else, and then delete both automatically.',
            'Records of processed subscription events stay for up to 180 days without any link to you, and deleted data can remain in our database backups until they expire, at most three months later. Usage and diagnostic data that you chose to share isn’t linked to your account; it is deleted automatically within 12 months. Apple and Google keep their own purchase records.',
          ],
        },
        {
          id: 'subscription',
          title: 'Cancel your subscription',
          blocks: [
            'Deleting your account does **not** cancel your subscription, because Apple or Google Play bills it. To stop it renewing, cancel it where you bought it:',
            {
              list: [
                '**iPhone:** open Settings, tap your name, then Subscriptions, choose Telemote and cancel, at least 24 hours before the renewal date.',
                '**Android:** open the Play Store app, tap your profile icon, then Payments & subscriptions > Subscriptions, choose Telemote and cancel, before the renewal date. You can also cancel at [play.google.com/store/account/subscriptions](https://play.google.com/store/account/subscriptions).',
              ],
            },
          ],
        },
      ],
      form: {
        noScript:
          'This form needs JavaScript. Without it, you can still delete your account in the app: open Settings and tap **Delete Account**.',
        emailLabel: 'Email address of your account',
        send: 'Email me a code',
        sent: 'If an account exists for {address}, we just emailed it a 6-digit code. Enter it below within 10 minutes.',
        codeLabel: '6-digit code',
        warning:
          'Your account and its data will be deleted permanently. This can’t be undone. A subscription billed by Apple or Google Play isn’t canceled automatically: cancel it in your Apple Account settings or in Google Play.',
        confirm: 'Delete my account',
        hint: 'Can’t find the email? Check your spam folder, or send a new code.',
        resend: 'Send a new code',
        changeEmail: 'Use a different email address',
        done: 'Your account has been deleted',
        doneDetail:
          'If Telemote is still on your phone, it signs out the next time it connects. If you have a subscription, remember to [cancel it](#subscription): deleting your account doesn’t cancel it.',
        messages: {
          resent: 'If an account exists for this address, we emailed it a new code. Only the newest code works.',
          resendWait: 'You can ask for a new code {when}.',
          invalidEmail: 'Enter a valid email address.',
          noCode: 'Enter the 6-digit code from the email.',
          invalidCode: 'That code isn’t right. Check the code in the newest email from us and try again.',
          lastAttempt: 'That code isn’t right. You have one more try; after that, you need a new code.',
          codeExpired: 'This code no longer works. Send a new code and enter the newest one.',
          tooManyAttempts: 'Too many wrong codes, so this code no longer works. Send a new code.',
          rateLimited: 'Too many tries. Try again {when}.',
          emailUnavailable: 'We can’t send emails right now. Try again later, or delete your account in the app.',
          network: 'We couldn’t reach our server. Check your internet connection and try again.',
          generic: 'Something went wrong on our side. Try again in a few minutes.',
        },
      },
    },

    notFound: {
      title: 'Page not found · Telemote',
      h1: 'This page isn’t here',
      body: 'The link may be old, or the address may be mistyped.',
      home: 'Go to the home page',
      support: 'Visit Support',
    },
  },
};
