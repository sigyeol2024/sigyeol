// Bigme 전자잉크 기기의 프론트라이트 칩(LM3630A)에 밝기 값을 직접 보낸다.
// 표준 안드로이드 밝기 설정은 이 기기들의 프론트라이트에 반영되지 않기 때문이다.
// 요청 번호: 0x7901 = 차가운 빛(밝기), 0x7902 = 따뜻한 빛. 인자는 int32 하나를 가리키는 포인터.
#include <jni.h>
#include <errno.h>
#include <fcntl.h>
#include <stdint.h>
#include <sys/ioctl.h>
#include <unistd.h>

JNIEXPORT jint JNICALL
Java_com_inkcomic_Light_nativeIoctl(JNIEnv *env, jclass cls, jint request, jint value) {
    (void) env;
    (void) cls;
    int fd = open("/dev/lm3630a", O_WRONLY | O_CLOEXEC);
    if (fd < 0) return -errno;
    int32_t arg[1];
    arg[0] = (int32_t) value;
    int rc = ioctl(fd, request, arg);
    int err = errno;
    close(fd);
    return rc < 0 ? -err : 0;
}
