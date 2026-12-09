module.exports = {
  '/api/**': { target: process.env['MANGA_API_URL'] ?? 'http://127.0.0.1:8080' },
};
