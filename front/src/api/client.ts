import axios from 'axios';

const client = axios.create({
  baseURL: '/api/hh',
  timeout: 15000,
  headers: { 'Content-Type': 'application/json' },
});

client.interceptors.request.use((config) => {
  const token = localStorage.getItem('satoken');
  if (token) {
    config.headers.set('satoken', token);
  }
  return config;
});

client.interceptors.response.use(
  (response) => {
    const body = response.data;
    if (body?.code && body.code !== '0') {
      alert(body.message || '请求失败');
      return Promise.reject(new Error(body.message || '请求失败'));
    }
    return response;
  },
  (error) => {
    if (error.response?.status === 401) {
      localStorage.removeItem('satoken');
      window.location.href = '/login';
    } else {
      alert(error.response?.data?.message || '网络连接失败');
    }
    return Promise.reject(error);
  },
);

export default client;
