/**
 * Dark theme by palette: the slate scale runs from the darkest surface (50) to the brightest text
 * (900), and the accent scales put dark tints at 50-200 and neon tones at 500-800. Pages keep
 * using ordinary class names (bg-slate-50, text-emerald-700) and get the dark look for free.
 * @type {import('tailwindcss').Config}
 */
export default {
  content: ['./index.html', './src/**/*.{ts,tsx}'],
  theme: {
    extend: {
      fontFamily: { sans: ['"Inter Variable"', 'Inter', 'system-ui', 'sans-serif'] },
      colors: {
        canvas: '#06090f',
        surface: '#0b111a',
        raised: '#111927',
        slate: {
          50: '#0f1622', 100: '#151e2d', 200: '#1e2939', 300: '#2a3649', 400: '#7a879b',
          500: '#8794a8', 600: '#a3aebf', 700: '#c2cad7', 800: '#dce2ea', 900: '#f1f5f9', 950: '#ffffff',
        },
        emerald: {
          50: '#04201a', 100: '#062b22', 200: '#0b4635', 300: '#11785a', 400: '#1fd197',
          500: '#2cf0a8', 600: '#3df5b0', 700: '#4dfcb9', 800: '#8dffd6', 900: '#c9ffec',
        },
        rose: {
          50: '#26070f', 100: '#350a16', 200: '#5a1226', 300: '#9c1f43', 400: '#ff4f7b',
          500: '#ff5a83', 600: '#ff6a8f', 700: '#ff7a9b', 800: '#ffa8bd', 900: '#ffd6e0',
        },
        indigo: {
          50: '#13112b', 100: '#1c1840', 200: '#2b2463', 300: '#4a3db0', 400: '#7f6bff',
          500: '#8b78ff', 600: '#7a63ff', 700: '#9e8cff', 800: '#c0b4ff', 900: '#e3ddff',
        },
        amber: {
          50: '#231904', 100: '#332405', 200: '#55400a', 300: '#9a7110', 400: '#ffbf2e',
          500: '#ffc845', 600: '#ffb81f', 700: '#ffcf5c', 800: '#ffdf8f', 900: '#fff0c7',
        },
        sky: {
          50: '#04202a', 100: '#062c3a', 200: '#0a4558', 300: '#0f7896', 400: '#2ee1ff',
          500: '#3be4ff', 600: '#22d8f5', 700: '#5ce9ff', 800: '#9af2ff', 900: '#d2faff',
        },
        violet: {
          50: '#1a0f2e', 100: '#241543', 200: '#3a2170', 300: '#6338c2', 400: '#b48cff',
          500: '#bb96ff', 600: '#a77bff', 700: '#c4a6ff', 800: '#dccaff', 900: '#efe6ff',
        },
      },
      boxShadow: {
        'glow-cyan': '0 0 0 1px rgba(46,225,255,.25), 0 0 24px -4px rgba(46,225,255,.35)',
        'glow-violet': '0 0 0 1px rgba(127,107,255,.35), 0 0 24px -4px rgba(127,107,255,.5)',
      },
    },
  },
  plugins: [],
}
