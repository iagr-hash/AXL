# bash completion for the AXL CLI.
# Load it in the current shell:  eval "$(axl completion bash)"
# Or install it:  axl completion bash > ~/.local/share/bash-completion/completions/axl

_axl_complete() {
    local cur prev commands opts
    cur="${COMP_WORDS[COMP_CWORD]}"
    prev="${COMP_WORDS[COMP_CWORD-1]}"
    commands="chat run models test auth completion help version"
    opts="-h --help -v --version -m --model -k --key -s --session --base-url"

    case "$prev" in
        -m|--model)
            local models
            models="$(axl __models 2>/dev/null | tr '\n' ' ')"
            COMPREPLY=( $(compgen -W "$models" -- "$cur") )
            return 0
            ;;
        -s|--session)
            local sessions
            sessions="$(axl __sessions 2>/dev/null | tr '\n' ' ')"
            COMPREPLY=( $(compgen -W "$sessions" -- "$cur") )
            return 0
            ;;
        completion)
            COMPREPLY=( $(compgen -W "bash zsh" -- "$cur") )
            return 0
            ;;
        -k|--key|--base-url|auth)
            return 0
            ;;
    esac

    if [[ "$cur" == -* ]]; then
        COMPREPLY=( $(compgen -W "$opts" -- "$cur") )
        return 0
    fi

    if [[ $COMP_CWORD -eq 1 ]]; then
        COMPREPLY=( $(compgen -W "$commands" -- "$cur") )
        return 0
    fi
    return 0
}
complete -F _axl_complete axl
